package vn.edu.epu.quanlyhoso.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.lucene.analysis.Analyzer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.junit.jupiter.api.Test;

import vn.edu.epu.quanlyhoso.attachment.entity.Attachment;
import vn.edu.epu.quanlyhoso.attachment.entity.AttachmentType;
import vn.edu.epu.quanlyhoso.attachment.repository.AttachmentRepository;
import vn.edu.epu.quanlyhoso.attachment.service.DocumentTextExtractorService;
import vn.edu.epu.quanlyhoso.project.entity.Project;
import vn.edu.epu.quanlyhoso.project.enums.ProjectStatus;
import vn.edu.epu.quanlyhoso.project.repository.ProjectRepository;
import vn.edu.epu.quanlyhoso.search.config.LuceneProjectSearchConfig;
import vn.edu.epu.quanlyhoso.search.dto.ProjectSearchCriteria;
import vn.edu.epu.quanlyhoso.search.impl.ProjectSearchIndexServiceImpl;
import vn.edu.epu.quanlyhoso.search.util.ProjectLuceneDocumentMapper;

/**
 * Kiểm thử tích hợp: Trích xuất nội dung PDF/DOCX bằng Apache Tika
 * và tìm kiếm toàn văn nội dung bên trong tệp đính kèm qua Apache Lucene.
 */
public class DocumentExtractionAndSearchTest {

    public static void main(String[] args) throws Exception {
        DocumentExtractionAndSearchTest test = new DocumentExtractionAndSearchTest();
        test.shouldExtractPdfAndDocxAndSearchByAttachmentContent();
        test.shouldRejectSpoofedPdfExtension();
        System.out.println("ALL TIKA + LUCENE ATTACHMENT SEARCH TESTS PASSED!");
    }

    @Test
    public void shouldExtractPdfAndDocxAndSearchByAttachmentContent() throws IOException {
        Path tempDir = Files.createTempDirectory("tika-lucene-test-");
        Path indexDir = tempDir.resolve("lucene-index");
        Path docxFile = tempDir.resolve("thuyet-minh.docx");
        Path pdfFile = tempDir.resolve("bao-cao.pdf");

        // 1. Tạo tệp DOCX chứa cụm từ tiếng Việt có dấu chỉ xuất hiện trong file đính kèm
        try (XWPFDocument doc = new XWPFDocument();
             FileOutputStream out = new FileOutputStream(docxFile.toFile())) {
            XWPFParagraph p = doc.createParagraph();
            p.createRun().setText("Kien truc vi dich vu va bao mat luoi dien thong minh tai Dai hoc Dien luc.");
            XWPFParagraph p2 = doc.createParagraph();
            p2.createRun().setText("Ứng dụng học sâu nhận diện bất thường thiết bị trạm biến áp.");
            doc.write(out);
        }

        // 2. Tạo tệp PDF thật chứa từ khóa đặc thù
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage();
            pdf.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(pdf, page)) {
                content.beginText();
                content.setFont(PDType1Font.HELVETICA, 12);
                content.newLineAtOffset(50, 700);
                content.showText("Blockchain audit trail for scientific research profile management.");
                content.endText();
            }
            pdf.save(pdfFile.toFile());
        }

        // 3. Kiểm tra trích xuất văn bản bằng Apache Tika
        DocumentTextExtractorService extractor = new DocumentTextExtractorService();
        String docxText = extractor.extractText(docxFile);
        String pdfText = extractor.extractText(pdfFile);

        assertTrue(docxText.contains("trạm biến áp"), "DOCX text must contain Vietnamese phrase");
        assertTrue(pdfText.contains("Blockchain audit trail"), "PDF text must contain English phrase");

        // 4. Kiểm tra MIME detection thật
        try (var docxStream = Files.newInputStream(docxFile);
             var pdfStream = Files.newInputStream(pdfFile)) {
            assertTrue(extractor.isSupportedDocument("thuyet-minh.docx",
                    extractor.detectMimeType(docxStream, "thuyet-minh.docx")));
            assertTrue(extractor.isSupportedDocument("bao-cao.pdf",
                    extractor.detectMimeType(pdfStream, "bao-cao.pdf")));
        }

        // 5. Lập chỉ mục Project + Attachment bằng ProjectSearchIndexServiceImpl và tìm kiếm
        Project project = new Project();
        project.setId(101);
        project.setTitle("Đề tài nghiên cứu khoa học năm 2026");
        project.setObjective("Xây dựng hệ thống thử nghiệm");
        project.setExpectedProduct("Phần mềm hoàn thiện");
        project.setFaculty("Công nghệ Thông tin");
        project.setStatus(ProjectStatus.COMPLETED);
        project.setEstimatedBudget(new BigDecimal("120000000"));

        Attachment attDocx = new Attachment();
        attDocx.setId(1L);
        attDocx.setProjectId(101L);
        attDocx.setFileName("thuyet-minh.docx");
        attDocx.setFilePath(docxFile.toString());
        attDocx.setFileType(AttachmentType.PROJECT_PROPOSAL);
        attDocx.setExtractedText(docxText);

        Attachment attPdf = new Attachment();
        attPdf.setId(2L);
        attPdf.setProjectId(101L);
        attPdf.setFileName("bao-cao.pdf");
        attPdf.setFilePath(pdfFile.toString());
        attPdf.setFileType(AttachmentType.PROJECT_FINAL);
        attPdf.setExtractedText(pdfText);

        ProjectRepository projectRepository = (ProjectRepository) Proxy.newProxyInstance(
                ProjectRepository.class.getClassLoader(),
                new Class<?>[] { ProjectRepository.class },
                (proxy, method, args) -> List.of(project));

        AttachmentRepository attachmentRepository = (AttachmentRepository) Proxy.newProxyInstance(
                AttachmentRepository.class.getClassLoader(),
                new Class<?>[] { AttachmentRepository.class },
                (proxy, method, args) -> "findByProjectId".equals(method.getName())
                        ? List.of(attDocx, attPdf)
                        : List.of());

        LuceneProjectSearchConfig config = new LuceneProjectSearchConfig();
        Analyzer analyzer = config.projectSearchAnalyzer();
        ProjectLuceneDocumentMapper mapper = new ProjectLuceneDocumentMapper();

        ProjectSearchIndexServiceImpl searchService = new ProjectSearchIndexServiceImpl(
                projectRepository,
                attachmentRepository,
                extractor,
                mapper,
                analyzer,
                indexDir);

        searchService.indexProject(project);

        // Tìm từ khóa tiếng Việt không dấu CHỈ có trong DOCX đính kèm
        ProjectSearchCriteria docxCriteria = new ProjectSearchCriteria();
        docxCriteria.setKeyword("tram bien ap");
        List<Integer> docxHits = searchService.searchProjectIds(docxCriteria);
        assertEquals(List.of(101), docxHits, "Should find project by unaccented keyword inside DOCX");

        // Tìm từ khóa CHỈ có trong PDF đính kèm
        ProjectSearchCriteria pdfCriteria = new ProjectSearchCriteria();
        pdfCriteria.setKeyword("blockchain audit");
        List<Integer> pdfHits = searchService.searchProjectIds(pdfCriteria);
        assertEquals(List.of(101), pdfHits, "Should find project by keyword inside PDF");

        System.out.println("[PASS] DOCX extracted: " + docxText);
        System.out.println("[PASS] PDF extracted : " + pdfText);
        System.out.println("[PASS] Search 'tram bien ap' -> projectIds=" + docxHits);
        System.out.println("[PASS] Search 'blockchain audit' -> projectIds=" + pdfHits);
    }

    @Test
    public void shouldRejectSpoofedPdfExtension() throws IOException {
        DocumentTextExtractorService extractor = new DocumentTextExtractorService();
        byte[] fakeContent = "<html><script>alert('xss')</script></html>".getBytes(StandardCharsets.UTF_8);
        String mime = extractor.detectMimeType(new ByteArrayInputStream(fakeContent), "malicious.pdf");
        assertFalse(extractor.isSupportedDocument("malicious.pdf", mime),
                "Spoofed HTML disguised as .pdf must be rejected");
        System.out.println("[PASS] Rejected spoofed .pdf with detected MIME: " + mime);
    }
}
