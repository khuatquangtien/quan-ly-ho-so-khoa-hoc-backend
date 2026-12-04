package vn.edu.epu.quanlyhoso.search.impl;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.LongPoint;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.FuzzyQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.FSDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import vn.edu.epu.quanlyhoso.attachment.entity.Attachment;
import vn.edu.epu.quanlyhoso.attachment.repository.AttachmentRepository;
import vn.edu.epu.quanlyhoso.attachment.service.AttachmentService;
import vn.edu.epu.quanlyhoso.attachment.service.DocumentTextExtractorService;
import vn.edu.epu.quanlyhoso.attachment.service.ExtractionResult;
import vn.edu.epu.quanlyhoso.project.entity.Project;
import vn.edu.epu.quanlyhoso.project.repository.ProjectRepository;
import vn.edu.epu.quanlyhoso.search.ProjectSearchIndexService;
import vn.edu.epu.quanlyhoso.search.dto.ProjectSearchCriteria;
import vn.edu.epu.quanlyhoso.search.dto.ProjectSearchIndexRebuildResponse;
import vn.edu.epu.quanlyhoso.search.util.ProjectLuceneDocumentMapper;
import vn.edu.epu.quanlyhoso.search.util.ProjectLuceneFieldNames;
import vn.edu.epu.quanlyhoso.search.util.VietnameseTextNormalizer;

@Service
public class ProjectSearchIndexServiceImpl implements ProjectSearchIndexService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectSearchIndexServiceImpl.class);
    private static final int MAX_SEARCH_RESULTS = 10000;
    private static final String[] NORMALIZED_SEARCH_FIELDS = {
            ProjectLuceneFieldNames.TITLE_NORMALIZED,
            ProjectLuceneFieldNames.OBJECTIVE_NORMALIZED,
            ProjectLuceneFieldNames.EXPECTED_PRODUCT_NORMALIZED,
            ProjectLuceneFieldNames.ATTACHMENT_CONTENT_NORMALIZED
    };

    private final ProjectRepository projectRepository;
    private final AttachmentRepository attachmentRepository;
    private final DocumentTextExtractorService documentTextExtractorService;
    private final ProjectLuceneDocumentMapper documentMapper;
    private final Analyzer analyzer;
    private final Path indexPath;
    // Lucene chỉ cho một IndexWriter trên một thư mục tại một thời điểm: tuần tự hóa mọi thao tác ghi
    // để request đồng thời không bị LockObtainFailedException (mất cập nhật chỉ mục).
    private final ReentrantLock writeLock = new ReentrantLock();

    public ProjectSearchIndexServiceImpl(
            ProjectRepository projectRepository,
            AttachmentRepository attachmentRepository,
            DocumentTextExtractorService documentTextExtractorService,
            ProjectLuceneDocumentMapper documentMapper,
            Analyzer projectSearchAnalyzer,
            Path projectLuceneIndexPath) {
        this.projectRepository = projectRepository;
        this.attachmentRepository = attachmentRepository;
        this.documentTextExtractorService = documentTextExtractorService;
        this.documentMapper = documentMapper;
        this.analyzer = projectSearchAnalyzer;
        this.indexPath = projectLuceneIndexPath;
    }

    @Override
    public ProjectSearchIndexRebuildResponse rebuildIndex() {
        writeLock.lock();
        try {
            return rebuildIndexLocked();
        } finally {
            writeLock.unlock();
        }
    }

    private ProjectSearchIndexRebuildResponse rebuildIndexLocked() {
        LocalDateTime startedAt = LocalDateTime.now();
        ProjectSearchIndexRebuildResponse response = new ProjectSearchIndexRebuildResponse();
        response.setStartedAt(startedAt);

        List<Project> projects = projectRepository.findAll();
        try {
            writeFullIndex(projects);
        } catch (IOException firstFailure) {
            // Thư mục chỉ mục có thể chứa tệp hỏng không ghi đè được -> xóa sạch rồi dựng lại một lần nữa.
            LOGGER.warn("Rebuild failed ({}). Wiping index directory and retrying.", firstFailure.getMessage());
            try {
                wipeIndexDirectory();
                writeFullIndex(projects);
            } catch (IOException exception) {
                LOGGER.error("Failed to rebuild project search index", exception);
                response.setIndexedCount(0);
                response.setSuccess(false);
                response.setMessage("Failed to rebuild project search index");
                response.setFinishedAt(LocalDateTime.now());
                return response;
            }
        }
        response.setIndexedCount(projects.size());
        response.setSuccess(true);
        response.setMessage("Project search index rebuilt successfully");
        response.setFinishedAt(LocalDateTime.now());
        return response;
    }

    private void writeFullIndex(List<Project> projects) throws IOException {
        ensureIndexDirectoryExists();
        IndexWriterConfig config = new IndexWriterConfig(analyzer);
        config.setOpenMode(IndexWriterConfig.OpenMode.CREATE);
        // Rebuild is the recovery path when the filesystem index is missing, stale, or out of sync with MySQL.
        try (FSDirectory directory = FSDirectory.open(indexPath);
             IndexWriter writer = new IndexWriter(directory, config)) {
            for (Project project : projects) {
                String attachmentText = loadAttachmentsText(project.getId());
                writer.addDocument(documentMapper.toDocument(project, attachmentText));
            }
            writer.commit();
        }
    }

    @Override
    public void indexProject(Project project) {
        writeLock.lock();
        try {
            // Nếu chỉ mục bị mất/hỏng, cập nhật từng tài liệu sẽ tạo ra chỉ mục CHỈ có một đề tài
            // (tìm kiếm trả kết quả thiếu mà không báo lỗi) -> dựng lại toàn bộ từ MySQL.
            if (!isIndexReadable()) {
                LOGGER.warn("Project search index missing or corrupted while indexing project id={}. Rebuilding.",
                        project.getId());
                rebuildIndexLocked();
                return;
            }
            String attachmentText = loadAttachmentsText(project.getId());
            try (FSDirectory directory = FSDirectory.open(indexPath);
                 IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
                writer.updateDocument(
                        new Term(ProjectLuceneFieldNames.ID, String.valueOf(project.getId())),
                        documentMapper.toDocument(project, attachmentText));
                writer.commit();
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to index project id: " + project.getId(), exception);
        } finally {
            writeLock.unlock();
        }
    }

    @Override
    public void deleteProject(Integer projectId) {
        writeLock.lock();
        try {
            if (!isIndexReadable()) {
                rebuildIndexLocked();
                return;
            }
            try (FSDirectory directory = FSDirectory.open(indexPath);
                 IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
                writer.deleteDocuments(new Term(ProjectLuceneFieldNames.ID, String.valueOf(projectId)));
                writer.commit();
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to delete project from search index id: " + projectId, exception);
        } finally {
            writeLock.unlock();
        }
    }

    @Override
    public List<Integer> searchProjectIds(ProjectSearchCriteria criteria) {
        try {
            return searchOnce(criteria);
        } catch (IOException firstFailure) {
            // Tự phục hồi: chỉ mục bị xóa, hỏng hoặc sai định dạng -> dựng lại từ MySQL rồi tìm lại một lần.
            LOGGER.warn("Project search index unusable ({}: {}). Rebuilding automatically.",
                    firstFailure.getClass().getSimpleName(), firstFailure.getMessage());
            ProjectSearchIndexRebuildResponse rebuild = rebuildIndex();
            if (!rebuild.isSuccess()) {
                throw new IllegalStateException("Project search index is unavailable and could not be rebuilt",
                        firstFailure);
            }
            try {
                return searchOnce(criteria);
            } catch (IOException exception) {
                throw new IllegalStateException("Failed to search project index after rebuild", exception);
            }
        }
    }

    @Override
    public boolean verifyAndRepairIndex() {
        long expected = projectRepository.count();
        Integer actual = countIndexedDocuments();
        if (actual != null && actual == expected) {
            LOGGER.info("Project search index healthy ({} documents)", actual);
            return false;
        }
        LOGGER.warn("Project search index {} (indexed={}, projects in DB={}). Rebuilding.",
                actual == null ? "missing or corrupted" : "out of sync", actual, expected);
        ProjectSearchIndexRebuildResponse response = rebuildIndex();
        if (!response.isSuccess()) {
            throw new IllegalStateException("Could not rebuild project search index");
        }
        return true;
    }

    private List<Integer> searchOnce(ProjectSearchCriteria criteria) throws IOException {
        Query query = buildQuery(criteria);
        try (FSDirectory directory = FSDirectory.open(indexPath);
             DirectoryReader reader = DirectoryReader.open(directory)) {
            IndexSearcher searcher = new IndexSearcher(reader);
            ScoreDoc[] scoreDocs = searcher.search(query, MAX_SEARCH_RESULTS).scoreDocs;
            LOGGER.debug("Lucene project search totalHits={}", scoreDocs.length);
            List<Integer> projectIds = new ArrayList<>();
            for (ScoreDoc scoreDoc : scoreDocs) {
                Document document = searcher.storedFields().document(scoreDoc.doc);
                projectIds.add(Integer.valueOf(document.get(ProjectLuceneFieldNames.ID)));
            }
            return projectIds;
        }
    }

    /** Số tài liệu trong chỉ mục, hoặc null nếu chỉ mục không tồn tại / không đọc được. */
    private Integer countIndexedDocuments() {
        if (!Files.isDirectory(indexPath)) {
            return null;
        }
        try (FSDirectory directory = FSDirectory.open(indexPath)) {
            if (!DirectoryReader.indexExists(directory)) {
                return null;
            }
            try (DirectoryReader reader = DirectoryReader.open(directory)) {
                return reader.numDocs();
            }
        } catch (IOException | RuntimeException exception) {
            return null;
        }
    }

    private boolean isIndexReadable() {
        return countIndexedDocuments() != null;
    }

    private void wipeIndexDirectory() throws IOException {
        if (!Files.isDirectory(indexPath)) {
            return;
        }
        try (var files = Files.list(indexPath)) {
            for (Path file : files.toList()) {
                Files.deleteIfExists(file);
            }
        }
    }

    private String loadAttachmentsText(Integer projectId) {
        if (projectId == null) {
            return "";
        }
        List<Attachment> attachments = attachmentRepository.findByProjectId(projectId.longValue());
        if (attachments == null || attachments.isEmpty()) {
            return "";
        }
        return attachments.stream()
                .map(this::resolveAttachmentText)
                .filter(text -> text != null && !text.isBlank())
                .collect(Collectors.joining(" "));
    }

    private String resolveAttachmentText(Attachment attachment) {
        if (attachment.getExtractedText() != null && !attachment.getExtractedText().isBlank()) {
            return attachment.getExtractedText();
        }
        // Backfill attachments uploaded before Tika integration (no extraction status yet) exactly once,
        // persisting the status so failed/scanned files are not re-parsed on every re-index.
        if (AttachmentService.needsExtraction(attachment)
                && attachment.getFilePath() != null && !attachment.getFilePath().isBlank()) {
            ExtractionResult extraction = documentTextExtractorService.extract(Paths.get(attachment.getFilePath()));
            AttachmentService.applyExtraction(attachment, extraction);
            try {
                attachmentRepository.save(attachment);
            } catch (RuntimeException exception) {
                LOGGER.warn("Cannot persist extracted text for attachment id={}: {}",
                        attachment.getId(), exception.getMessage());
            }
            return extraction.text();
        }
        return "";
    }

    private Query buildQuery(ProjectSearchCriteria criteria) throws IOException {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        boolean hasClause = false;

        if (criteria.getKeyword() != null && !criteria.getKeyword().isBlank()) {
            // The same Vietnamese normalization is used for query text and indexed normalized fields.
            String normalizedKeyword = VietnameseTextNormalizer.normalize(criteria.getKeyword());
            List<String> keywordTokens = analyzeKeyword(normalizedKeyword);
            if (keywordTokens.isEmpty()) {
                // Từ khóa chỉ gồm ký tự đặc biệt (ví dụ "*:*", "%"): không có gì để khớp,
                // không được hiểu thành "không lọc" và trả về toàn bộ đề tài.
                return new MatchNoDocsQuery();
            }
            for (String keywordToken : keywordTokens) {
                BooleanQuery.Builder tokenQuery = new BooleanQuery.Builder();
                for (String searchField : NORMALIZED_SEARCH_FIELDS) {
                    tokenQuery.add(new TermQuery(new Term(searchField, keywordToken)), Occur.SHOULD);
                    Query fuzzyQuery = buildFuzzyQuery(searchField, keywordToken);
                    if (fuzzyQuery != null) {
                        tokenQuery.add(fuzzyQuery, Occur.SHOULD);
                    }
                }
                builder.add(tokenQuery.build(), Occur.MUST);
            }
            hasClause = !keywordTokens.isEmpty();
            LOGGER.debug(
                    "Searching projects. originalKeyword=\"{}\", normalizedKeyword=\"{}\", tokens={}, query={}",
                    criteria.getKeyword(),
                    normalizedKeyword,
                    keywordTokens,
                    builder.build());
        }

        Query estimatedBudgetQuery = buildBudgetRangeQuery(
                ProjectLuceneFieldNames.ESTIMATED_BUDGET,
                criteria.getMinEstimatedBudget(),
                criteria.getMaxEstimatedBudget());
        if (estimatedBudgetQuery != null) {
            builder.add(estimatedBudgetQuery, Occur.MUST);
            hasClause = true;
        }

        Query approvedBudgetQuery = buildBudgetRangeQuery(
                ProjectLuceneFieldNames.APPROVED_BUDGET,
                criteria.getMinApprovedBudget(),
                criteria.getMaxApprovedBudget());
        if (approvedBudgetQuery != null) {
            builder.add(approvedBudgetQuery, Occur.MUST);
            hasClause = true;
        }

        return hasClause ? builder.build() : new MatchAllDocsQuery();
    }

    private Query buildBudgetRangeQuery(String fieldName, BigDecimal minBudget, BigDecimal maxBudget) {
        if (minBudget == null && maxBudget == null) {
            return null;
        }
        // Lucene LongPoint needs integer values, so decimal budgets are scaled consistently before range querying.
        long minValue = minBudget == null ? Long.MIN_VALUE : documentMapper.toBudgetLong(minBudget);
        long maxValue = maxBudget == null ? Long.MAX_VALUE : documentMapper.toBudgetLong(maxBudget);
        return LongPoint.newRangeQuery(fieldName, minValue, maxValue);
    }

    private List<String> analyzeKeyword(String keyword) throws IOException {
        List<String> tokens = new ArrayList<>();
        try (TokenStream tokenStream = analyzer.tokenStream(ProjectLuceneFieldNames.TITLE_NORMALIZED, keyword)) {
            CharTermAttribute termAttribute = tokenStream.addAttribute(CharTermAttribute.class);
            tokenStream.reset();
            while (tokenStream.incrementToken()) {
                tokens.add(termAttribute.toString());
            }
            tokenStream.end();
        }
        return tokens;
    }

    private Query buildFuzzyQuery(String searchField, String keywordToken) {
        int tokenLength = keywordToken.length();
        if (tokenLength < 3) {
            return null;
        }
        // Fuzzy search handles small typos, but short tokens are skipped to avoid noisy matches.
        int maxEdits = tokenLength >= 7 ? 2 : 1;
        return new FuzzyQuery(new Term(searchField, keywordToken), maxEdits);
    }

    private void ensureIndexDirectoryExists() throws IOException {
        Files.createDirectories(indexPath);
    }
}
