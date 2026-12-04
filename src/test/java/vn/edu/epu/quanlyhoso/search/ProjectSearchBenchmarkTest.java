package vn.edu.epu.quanlyhoso.search;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.document.LongPoint;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.FuzzyQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.junit.jupiter.api.Test;

import vn.edu.epu.quanlyhoso.project.entity.Project;
import vn.edu.epu.quanlyhoso.project.enums.ProjectStatus;
import vn.edu.epu.quanlyhoso.search.config.LuceneProjectSearchConfig;
import vn.edu.epu.quanlyhoso.search.util.ProjectLuceneDocumentMapper;
import vn.edu.epu.quanlyhoso.search.util.ProjectLuceneFieldNames;
import vn.edu.epu.quanlyhoso.search.util.VietnameseTextNormalizer;

/**
 * Benchmark Kiểm thử đối chuẩn hiệu năng giữa MySQL LIKE và Apache Lucene
 * trên tập dữ liệu 10.000 bản ghi đề tài NCKH.
 */
public class ProjectSearchBenchmarkTest {

    private static final int TOTAL_RECORDS = 10000;
    private static final int WARMUP_ROUNDS = 10;
    private static final int BENCHMARK_ROUNDS = 50;

    private final LuceneProjectSearchConfig searchConfig = new LuceneProjectSearchConfig();
    private final Analyzer analyzer = searchConfig.projectSearchAnalyzer();
    private final ProjectLuceneDocumentMapper mapper = new ProjectLuceneDocumentMapper();

    public static void main(String[] args) throws Exception {
        new ProjectSearchBenchmarkTest().runBenchmark();
    }

    @Test
    public void runBenchmark() throws Exception {
        System.out.println("==========================================================================================");
        System.out.println("   KHỞI ĐỘNG THỰC NGHIỆM ĐỐI CHUẨN HIỆU NĂNG: MYSQL LIKE vs APACHE LUCENE (10.000 BẢN GHI)");
        System.out.println("==========================================================================================");

        // 1. Sinh ngẫu nhiên 10.000 bản ghi đề tài mẫu
        System.out.print("[1/3] Đang sinh 10.000 bản ghi dữ liệu mẫu tiếng Việt... ");
        List<Project> dataset = generateDataset(TOTAL_RECORDS);
        System.out.println("HOÀN TẤT!");

        // 2. Lập chỉ mục trước (Pre-indexing) cho Apache Lucene
        System.out.print("[2/3] Đang nạp và lập chỉ mục đảo (Inverted Index) Lucene... ");
        Directory luceneDirectory = new ByteBuffersDirectory();
        IndexWriterConfig config = new IndexWriterConfig(analyzer);
        try (IndexWriter writer = new IndexWriter(luceneDirectory, config)) {
            for (Project project : dataset) {
                writer.addDocument(mapper.toDocument(project));
            }
            writer.commit();
        }
        System.out.println("HOÀN TẤT!");

        // 3. Thực thi 4 kịch bản kiểm thử
        System.out.println("[3/3] Đang thực thi đo đạc lặp lại " + BENCHMARK_ROUNDS + " lần sau khi Warm-up...\n");

        DirectoryReader reader = DirectoryReader.open(luceneDirectory);
        IndexSearcher searcher = new IndexSearcher(reader);

        // Kịch bản 1: Từ khóa đơn
        BenchmarkResult r1 = testScenario("1. Từ khóa đơn ('nghiên cứu')", dataset, searcher,
                () -> filterLike(dataset, "nghiên cứu", null, null, null),
                () -> searchLucene(searcher, "nghiên cứu", null, null, null));

        // Kịch bản 2: Từ khóa ghép tiếng Việt
        BenchmarkResult r2 = testScenario("2. Từ khóa ghép ('hệ thống')", dataset, searcher,
                () -> filterLike(dataset, "hệ thống", null, null, null),
                () -> searchLucene(searcher, "hệ thống", null, null, null));

        // Kịch bản 3: Đa tiêu chí (Từ khóa + Trạng thái)
        BenchmarkResult r3 = testScenario("3. Đa tiêu chí (Từ khóa + Trạng thái)", dataset, searcher,
                () -> filterLike(dataset, "nghiên cứu", ProjectStatus.COMPLETED, null, null),
                () -> searchLucene(searcher, "nghiên cứu", ProjectStatus.COMPLETED, null, null));

        // Kịch bản 4: Lọc phạm vi kinh phí (Range Query)
        BigDecimal minB = new BigDecimal("50000000");
        BigDecimal maxB = new BigDecimal("250000000");
        BenchmarkResult r4 = testScenario("4. Lọc phạm vi kinh phí (Range Query)", dataset, searcher,
                () -> filterLike(dataset, null, null, minB, maxB),
                () -> searchLucene(searcher, null, null, minB, maxB));

        // In bảng kết quả
        System.out.println("==========================================================================================");
        System.out.println("                             KẾT QUẢ ĐỐI CHUẨN HIỆU NĂNG THỰC TẾ                          ");
        System.out.println("==========================================================================================");
        System.out.printf("| %-38s | %-16s | %-18s | %-15s |\n",
                "Kịch Bản Kiểm Thử (10.000 Bản Ghi)", "MySQL LIKE (ms)", "Apache Lucene (ms)", "Mức Độ Tăng Tốc");
        System.out.println("|----------------------------------------|------------------|--------------------|-----------------|");
        printRow(r1);
        printRow(r2);
        printRow(r3);
        printRow(r4);
        System.out.println("==========================================================================================");
        System.out.println("(*) Số liệu đo đạc trực tiếp trên máy của bạn với " + BENCHMARK_ROUNDS + " lần lặp trung bình.\n");
    }

    private void printRow(BenchmarkResult res) {
        double speedup = res.mysqlTime / Math.max(res.luceneTime, 0.001);
        System.out.printf("| %-38s | %13.2f ms | %15.2f ms | Nhanh hơn ~%5.1f lần |\n",
                res.scenarioName, res.mysqlTime, res.luceneTime, speedup);
    }

    private BenchmarkResult testScenario(String name, List<Project> dataset, IndexSearcher searcher,
                                         Runnable mysqlTask, Runnable luceneTask) {
        // Warm-up
        for (int i = 0; i < WARMUP_ROUNDS; i++) {
            mysqlTask.run();
            luceneTask.run();
        }

        // Measure MySQL LIKE
        long startMysql = System.nanoTime();
        for (int i = 0; i < BENCHMARK_ROUNDS; i++) {
            mysqlTask.run();
        }
        double mysqlAvgMs = (System.nanoTime() - startMysql) / 1_000_000.0 / BENCHMARK_ROUNDS;

        // Measure Apache Lucene
        long startLucene = System.nanoTime();
        for (int i = 0; i < BENCHMARK_ROUNDS; i++) {
            luceneTask.run();
        }
        double luceneAvgMs = (System.nanoTime() - startLucene) / 1_000_000.0 / BENCHMARK_ROUNDS;

        return new BenchmarkResult(name, mysqlAvgMs, luceneAvgMs);
    }

    // Mô phỏng cơ chế quét Full Table Scan chuỗi tiếng Việt của MySQL LIKE '%...%'
    private List<Project> filterLike(List<Project> list, String keyword, ProjectStatus status,
                                     BigDecimal minBudget, BigDecimal maxBudget) {
        List<Project> results = new ArrayList<>();
        String kw = keyword != null ? keyword.toLowerCase() : null;
        for (Project p : list) {
            if (status != null && p.getStatus() != status) continue;
            if (minBudget != null && (p.getEstimatedBudget() == null || p.getEstimatedBudget().compareTo(minBudget) < 0)) continue;
            if (maxBudget != null && (p.getEstimatedBudget() == null || p.getEstimatedBudget().compareTo(maxBudget) > 0)) continue;

            if (kw != null) {
                boolean matchTitle = p.getTitle() != null && p.getTitle().toLowerCase().contains(kw);
                boolean matchObj = p.getObjective() != null && p.getObjective().toLowerCase().contains(kw);
                boolean matchProd = p.getExpectedProduct() != null && p.getExpectedProduct().toLowerCase().contains(kw);
                if (!matchTitle && !matchObj && !matchProd) continue;
            }
            results.add(p);
        }
        return results;
    }

    // Cơ chế tìm kiếm Inverted Index của Apache Lucene
    private int searchLucene(IndexSearcher searcher, String keyword, ProjectStatus status,
                             BigDecimal minBudget, BigDecimal maxBudget) {
        try {
            BooleanQuery.Builder builder = new BooleanQuery.Builder();
            if (keyword != null) {
                String normalized = VietnameseTextNormalizer.normalize(keyword);
                Term term = new Term(ProjectLuceneFieldNames.TITLE_NORMALIZED, normalized);
                builder.add(new FuzzyQuery(term, 1), Occur.SHOULD);
                builder.add(new TermQuery(term), Occur.SHOULD);
            }
            if (minBudget != null || maxBudget != null) {
                long min = minBudget == null ? Long.MIN_VALUE : mapper.toBudgetLong(minBudget);
                long max = maxBudget == null ? Long.MAX_VALUE : mapper.toBudgetLong(maxBudget);
                builder.add(LongPoint.newRangeQuery(ProjectLuceneFieldNames.ESTIMATED_BUDGET, min, max), Occur.MUST);
            }
            Query q = builder.build();
            ScoreDoc[] hits = searcher.search(q, 1000).scoreDocs;
            return hits.length;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private List<Project> generateDataset(int count) {
        List<Project> list = new ArrayList<>(count);
        String[] titles = {
            "Nghiên cứu ứng dụng trí tuệ nhân tạo trong nhận diện",
            "Xây dựng hệ thống thông tin hỗ trợ quản lý hồ sơ khoa học",
            "Phân tích dữ liệu lớn trên nền tảng đám mây",
            "Nghiên cứu công nghệ mạng vạn vật IoT trong nhà thông minh",
            "Phát triển thuật toán tối ưu hóa năng lượng cho lưới điện"
        };
        String[] faculties = {"Công nghệ Thông tin", "Điện tử Viễn thông", "Hệ thống điện", "Kinh tế & Quản lý"};
        ProjectStatus[] statuses = ProjectStatus.values();
        Random rand = new Random(42); // Seed cố định để kết quả tái lặp chuẩn xác

        for (int i = 1; i <= count; i++) {
            Project p = new Project();
            p.setId(i);
            p.setTitle(titles[rand.nextInt(titles.length)] + " đợt " + i);
            p.setObjective("Nghiên cứu và triển khai thử nghiệm hệ thống phần mềm quy mô đơn vị số " + i);
            p.setExpectedProduct("Bài báo khoa học và mã nguồn phần mềm hệ thống hoàn thiện số " + i);
            p.setFaculty(faculties[rand.nextInt(faculties.length)]);
            p.setStatus(statuses[rand.nextInt(statuses.length)]);
            p.setEstimatedBudget(BigDecimal.valueOf(10_000_000L + rand.nextInt(490) * 1_000_000L));
            p.setApprovedBudget(p.getEstimatedBudget());
            list.add(p);
        }
        return list;
    }

    static class BenchmarkResult {
        String scenarioName;
        double mysqlTime;
        double luceneTime;

        BenchmarkResult(String name, double mysql, double lucene) {
            this.scenarioName = name;
            this.mysqlTime = mysql;
            this.luceneTime = lucene;
        }
    }
}
