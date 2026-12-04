package vn.edu.epu.quanlyhoso.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.AopTestUtils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.edu.epu.quanlyhoso.attachment.service.DocumentTextExtractorService;
import vn.edu.epu.quanlyhoso.attachment.service.ExtractionResult;
import vn.edu.epu.quanlyhoso.project.entity.Project;
import vn.edu.epu.quanlyhoso.project.service.ProjectService;
import vn.edu.epu.quanlyhoso.search.dto.ProjectSearchCriteria;

/**
 * Đánh giá hiệu quả và tốc độ truy xuất trên MySQL 8 thật (Testcontainers), không mô phỏng.
 *
 * <p>So sánh trên cùng bộ dữ liệu (mặc định 10.000 đề tài + 10.000 tệp đính kèm đã trích xuất):
 * <ol>
 *   <li>Lucene – đường tìm kiếm chính của hệ thống.</li>
 *   <li>Dự phòng hiện tại của hệ thống – {@code ProjectServiceImpl.fallbackSearchProjects} (findAll + lọc Java), gọi thật.</li>
 *   <li>SQL LIKE trên bảng projects.</li>
 *   <li>SQL LIKE trên projects JOIN attachments (có tìm trong nội dung tệp).</li>
 *   <li>MySQL FULLTEXT (BOOLEAN MODE) trên projects và attachments.</li>
 *   <li>API đầu-cuối GET /api/admin/projects (Lucene + nạp thực thể + JSON).</li>
 * </ol>
 * Kết quả ghi ra {@code target/evaluation/search-performance.md}.
 * Số lượng đề tài chỉnh bằng -Dbenchmark.projects=N.
 */
class SearchPerformanceEvaluationIT extends MySqlIntegrationTestBase {

    private static final int PROJECTS = Integer.getInteger("benchmark.projects", 10_000);
    private static final int PLANTED = 30;
    private static final Path REPORT = Path.of("target", "evaluation", "search-performance.md");

    private static final String[] VOCABULARY = {
            "trí tuệ nhân tạo", "học máy", "xử lý ảnh", "mạng nơ-ron", "điều khiển tự động",
            "lưới điện thông minh", "vật liệu mới", "cảm biến", "internet vạn vật", "phân tích dữ liệu",
            "tối ưu hóa", "hệ thống nhúng", "an toàn thông tin", "kinh tế số", "quản trị doanh nghiệp",
            "môi trường", "biến đổi khí hậu", "thủy văn", "giao thông", "tự động hóa", "robot công nghiệp",
            "chuyển đổi số", "y sinh", "vi mạch", "truyền thông số", "thị giác máy tính",
            "xử lý ngôn ngữ tự nhiên", "điện tử công suất", "động cơ điện", "máy biến áp", "bảo vệ rơ le",
            "chất lượng điện", "ổn định hệ thống", "kế toán", "tài chính", "chuỗi cung ứng", "giáo dục",
            "đào tạo trực tuyến", "phần mềm", "dự báo phụ tải" };
    private static final String[] FACULTIES = {
            "Công nghệ Thông tin", "Kỹ thuật Điện", "Điều khiển và Tự động hóa", "Quản trị Kinh doanh",
            "Năng lượng Mới", "Cơ khí", "Môi trường" };
    private static final String[] STATUSES = { "PENDING", "ONGOING", "COMPLETED", "REJECTED" };

    /**
     * Lớp cha đặt socketTimeout=5s để mô phỏng MySQL treo; benchmark có truy vấn quét toàn bảng và
     * lệnh tạo chỉ mục FULLTEXT trên hàng chục MB văn bản nên cần thời hạn dài hơn.
     */
    @DynamicPropertySource
    static void benchmarkProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> MYSQL.getJdbcUrl()
                + "?useUnicode=true&characterEncoding=UTF-8&connectTimeout=3000&socketTimeout=300000");
    }

    @Autowired
    private ProjectService projectService;
    @Autowired
    private DocumentTextExtractorService extractorService;

    private record QueryCase(String label, String keyword, Set<Integer> relevant) {
    }

    private record Stats(int runs, double p50, double p95, double p99, double mean) {
        String row() {
            return String.format(Locale.ROOT, "%d | %.2f | %.2f | %.2f | %.2f", runs, p50, p95, p99, mean);
        }
    }

    private record Quality(int returned, int relevantReturned, int relevantTotal, int relevantInTopK) {
        double recall() {
            return relevantTotal == 0 ? 1 : (double) relevantReturned / relevantTotal;
        }

        double precision() {
            return returned == 0 ? 0 : (double) relevantReturned / returned;
        }

        double precisionAtK() {
            return relevantTotal == 0 ? 0 : (double) relevantInTopK / relevantTotal;
        }
    }

    @FunctionalInterface
    private interface Search {
        List<Integer> run(String keyword) throws Exception;
    }

    @Test
    void evaluateSearchAndExtractionPerformanceOnRealMySql() throws Exception {
        StringBuilder report = new StringBuilder();
        report.append("# Kết quả đo hiệu năng tìm kiếm và trích xuất (MySQL 8 thật)\n\n");
        report.append(String.format(Locale.ROOT,
                "- Môi trường: Java %s, %d CPU logic, MySQL 8.0.36 (Docker), Lucene %s\n",
                System.getProperty("java.version"), Runtime.getRuntime().availableProcessors(),
                org.apache.lucene.util.Version.LATEST));

        // ---------- 1. Nạp dữ liệu ----------
        TestUser leader = createLecturer("chu_nhiem_benchmark");
        long seedStart = System.nanoTime();
        List<QueryCase> cases = seed(leader.lecturerId());
        double seedSeconds = (System.nanoTime() - seedStart) / 1e9;
        long textBytes = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(LENGTH(extracted_text)),0) FROM attachments", Long.class);

        // ---------- 2. Dựng chỉ mục Lucene ----------
        long rebuildStart = System.nanoTime();
        assertThat(projectSearchIndexService.rebuildIndex().isSuccess()).isTrue();
        double rebuildSeconds = (System.nanoTime() - rebuildStart) / 1e9;
        long indexBytes = directorySize(INDEX_DIR);

        report.append(String.format(Locale.ROOT,
                "- Dữ liệu: %,d đề tài, %,d tệp đính kèm, %.1f MB văn bản trích xuất; nạp bằng JDBC batch trong %.1f s\n",
                PROJECTS, PROJECTS, textBytes / 1e6, seedSeconds));
        report.append(String.format(Locale.ROOT,
                "- Dựng toàn bộ chỉ mục Lucene: %.1f s (%.0f đề tài/s), dung lượng chỉ mục %.1f MB\n\n",
                rebuildSeconds, PROJECTS / rebuildSeconds, indexBytes / 1e6));

        // ---------- 3. MySQL FULLTEXT (để so sánh công bằng với một giải pháp có sẵn của MySQL) ----------
        long ftStart = System.nanoTime();
        jdbcTemplate.execute("ALTER TABLE projects ADD FULLTEXT INDEX ft_eval_projects (title, objective, expected_product)");
        jdbcTemplate.execute("ALTER TABLE attachments ADD FULLTEXT INDEX ft_eval_attachments (extracted_text)");
        double ftSeconds = (System.nanoTime() - ftStart) / 1e9;
        report.append(String.format(Locale.ROOT, "- Tạo chỉ mục MySQL FULLTEXT: %.1f s\n\n", ftSeconds));

        try {
            Map<String, Search> methods = new LinkedHashMap<>();
            methods.put("Lucene (hệ thống)", this::lucene);
            methods.put("Dự phòng hiện tại: findAll + lọc Java", this::currentFallback);
            methods.put("SQL LIKE (projects)", this::sqlLikeProjects);
            methods.put("SQL LIKE (projects JOIN attachments)", this::sqlLikeWithAttachments);
            methods.put("MySQL FULLTEXT BOOLEAN (projects + attachments)", this::mysqlFullText);
            methods.put("API GET /api/admin/projects (Lucene đầu-cuối)", this::api);
            Map<String, Integer> iterations = Map.of(
                    "Lucene (hệ thống)", 300,
                    "Dự phòng hiện tại: findAll + lọc Java", 15,
                    "SQL LIKE (projects)", 40,
                    "SQL LIKE (projects JOIN attachments)", 15,
                    "MySQL FULLTEXT BOOLEAN (projects + attachments)", 200,
                    "API GET /api/admin/projects (Lucene đầu-cuối)", 150);

            // ---------- 4. Chất lượng kết quả ----------
            report.append("## Chất lượng kết quả\n\n");
            report.append("Tập đúng: mỗi truy vấn có ").append(PLANTED).append(" đề tài liên quan được cài sẵn. ")
                    .append("Recall = tỉ lệ đề tài liên quan tìm được; Precision = tỉ lệ kết quả trả về là đúng; ")
                    .append("P@").append(PLANTED).append(" = tỉ lệ đúng trong ").append(PLANTED)
                    .append(" kết quả đầu (chỉ có nghĩa với phương pháp có xếp hạng).\n\n");
            report.append("| Phương pháp | Truy vấn | Trả về | Recall | Precision | P@").append(PLANTED).append(" |\n");
            report.append("|---|---|---|---|---|---|\n");
            Map<String, Map<String, Quality>> qualities = new LinkedHashMap<>();
            for (Map.Entry<String, Search> method : methods.entrySet()) {
                for (QueryCase queryCase : cases) {
                    Quality quality = quality(method.getValue().run(queryCase.keyword()), queryCase.relevant());
                    qualities.computeIfAbsent(method.getKey(), k -> new LinkedHashMap<>()).put(queryCase.label(), quality);
                    report.append(String.format(Locale.ROOT, "| %s | %s | %d | %.0f%% | %.0f%% | %.0f%% |\n",
                            method.getKey(), queryCase.label(), quality.returned(), quality.recall() * 100,
                            quality.precision() * 100, quality.precisionAtK() * 100));
                }
            }

            // ---------- 5. Độ trễ ----------
            report.append("\n## Độ trễ (ms) – đo tuần tự sau khi khởi động nóng, gộp 4 truy vấn\n\n");
            report.append("| Phương pháp | Số lần đo | p50 | p95 | p99 | Trung bình |\n|---|---|---|---|---|---|\n");
            Map<String, Stats> latency = new LinkedHashMap<>();
            for (Map.Entry<String, Search> method : methods.entrySet()) {
                Stats stats = measure(method.getValue(), cases, iterations.get(method.getKey()));
                latency.put(method.getKey(), stats);
                report.append("| ").append(method.getKey()).append(" | ").append(stats.row()).append(" |\n");
            }

            // ---------- 6. Thông lượng đồng thời ----------
            report.append("\n## Thông lượng khi nhiều người dùng tìm kiếm đồng thời (API đầu-cuối)\n\n");
            report.append("| Luồng đồng thời | Tổng yêu cầu | Thời gian (s) | Yêu cầu/giây | p95 (ms) |\n|---|---|---|---|---|\n");
            for (int threads : new int[] { 1, 4, 8, 16 }) {
                report.append(concurrentApi(cases, threads, 400)).append('\n');
            }

            // ---------- 7. Trích xuất văn bản ----------
            report.append("\n## Tốc độ trích xuất văn bản (Apache Tika) và tải tệp lên\n\n");
            report.append(extractionBenchmark(leader));

            Files.createDirectories(REPORT.getParent());
            Files.writeString(REPORT, report.toString(), StandardCharsets.UTF_8);
            System.out.println(report);

            // ---------- Kiểm chứng các nhận định chính của báo cáo ----------
            Map<String, Quality> lucene = qualities.get("Lucene (hệ thống)");
            assertThat(lucene.values()).allSatisfy(q -> assertThat(q.recall()).isEqualTo(1.0));
            assertThat(lucene.values()).allSatisfy(q -> assertThat(q.precisionAtK()).isEqualTo(1.0));
            assertThat(qualities.get("SQL LIKE (projects)").get("Q3 chỉ có trong tệp đính kèm").recall()).isZero();
            assertThat(qualities.get("Dự phòng hiện tại: findAll + lọc Java").get("Q2 không dấu").recall()).isZero();
            assertThat(latency.get("Lucene (hệ thống)").p95())
                    .isLessThan(latency.get("SQL LIKE (projects JOIN attachments)").p95());
        } finally {
            jdbcTemplate.execute("ALTER TABLE projects DROP INDEX ft_eval_projects");
            jdbcTemplate.execute("ALTER TABLE attachments DROP INDEX ft_eval_attachments");
        }
    }

    // ===================== Dữ liệu =====================

    private List<QueryCase> seed(Integer leaderId) {
        Random random = new Random(42);
        Set<Integer> solar = new HashSet<>();
        Set<Integer> hydrogen = new HashSet<>();
        Set<Integer> blockchain = new HashSet<>();
        List<Integer> ids = new ArrayList<>();
        for (int i = 1; i <= PROJECTS; i++) {
            ids.add(i);
        }
        java.util.Collections.shuffle(ids, random);
        solar.addAll(ids.subList(0, PLANTED));
        hydrogen.addAll(ids.subList(PLANTED, 2 * PLANTED));
        blockchain.addAll(ids.subList(2 * PLANTED, 3 * PLANTED));

        List<Object[]> projects = new ArrayList<>(PROJECTS);
        List<Object[]> attachments = new ArrayList<>(PROJECTS);
        for (int id = 1; id <= PROJECTS; id++) {
            String title = "Nghiên cứu " + phrase(random) + " và " + phrase(random);
            if (solar.contains(id)) {
                title = "Nghiên cứu hệ thống năng lượng mặt trời cho " + phrase(random);
            } else if (blockchain.contains(id)) {
                title = "Ứng dụng blockchain trong " + phrase(random);
            }
            String objective = "Mục tiêu: " + phrase(random) + ", " + phrase(random) + ", " + phrase(random);
            String product = "Bài báo, phần mềm thử nghiệm về " + phrase(random);
            StringBuilder text = new StringBuilder();
            while (text.length() < 1_800) {
                text.append(phrase(random)).append(". ");
            }
            if (hydrogen.contains(id)) {
                text.insert(text.length() / 2, " Thiết kế pin nhiên liệu hydro cho hệ thống lưu trữ. ");
            }
            projects.add(new Object[] { id, title, objective, product,
                    50_000_000L + random.nextInt(450) * 1_000_000L, STATUSES[random.nextInt(STATUSES.length)],
                    FACULTIES[random.nextInt(FACULTIES.length)], leaderId });
            attachments.add(new Object[] { "thuyet-minh-" + id + ".docx", "/khong-ton-tai/" + id + ".docx", id,
                    text.toString() });
        }
        jdbcTemplate.batchUpdate("INSERT INTO projects (id, title, objective, expected_product, estimated_budget, "
                + "approved_budget, status, faculty, leader_id) VALUES (?,?,?,?,?,0,?,?,?)", projects);
        jdbcTemplate.batchUpdate("INSERT INTO attachments (file_name, file_path, file_type, project_id, "
                + "extracted_text, extraction_status, extracted_at) VALUES (?,?,'PROJECT_PROPOSAL',?,?,'SUCCESS',NOW())",
                attachments);
        return List.of(
                new QueryCase("Q1 có dấu", "năng lượng mặt trời", solar),
                new QueryCase("Q2 không dấu", "nang luong mat troi", solar),
                new QueryCase("Q3 chỉ có trong tệp đính kèm", "pin nhiên liệu hydro", hydrogen),
                new QueryCase("Q4 gõ sai chính tả", "blockchian", blockchain));
    }

    private static String phrase(Random random) {
        return VOCABULARY[random.nextInt(VOCABULARY.length)];
    }

    // ===================== Các phương pháp tìm kiếm =====================

    private List<Integer> lucene(String keyword) {
        ProjectSearchCriteria criteria = new ProjectSearchCriteria();
        criteria.setKeyword(keyword);
        return projectSearchIndexService.searchProjectIds(criteria);
    }

    @SuppressWarnings("unchecked")
    private List<Integer> currentFallback(String keyword) throws Exception {
        Object target = AopTestUtils.getUltimateTargetObject(projectService);
        Method fallback = target.getClass().getDeclaredMethod("fallbackSearchProjects", ProjectSearchCriteria.class);
        fallback.setAccessible(true);
        ProjectSearchCriteria criteria = new ProjectSearchCriteria();
        criteria.setKeyword(keyword);
        return ((List<Project>) fallback.invoke(target, criteria)).stream().map(Project::getId).toList();
    }

    private List<Integer> sqlLikeProjects(String keyword) {
        String like = "%" + keyword + "%";
        return jdbcTemplate.queryForList("SELECT id FROM projects WHERE title LIKE ? OR objective LIKE ? "
                + "OR expected_product LIKE ?", Integer.class, like, like, like);
    }

    private List<Integer> sqlLikeWithAttachments(String keyword) {
        String like = "%" + keyword + "%";
        return jdbcTemplate.queryForList("SELECT DISTINCT p.id FROM projects p LEFT JOIN attachments a "
                + "ON a.project_id = p.id WHERE p.title LIKE ? OR p.objective LIKE ? OR p.expected_product LIKE ? "
                + "OR a.extracted_text LIKE ?", Integer.class, like, like, like, like);
    }

    private List<Integer> mysqlFullText(String keyword) {
        String booleanQuery = Arrays.stream(keyword.trim().split("\\s+")).map(word -> "+" + word)
                .reduce((a, b) -> a + " " + b).orElse("");
        return jdbcTemplate.queryForList("SELECT id FROM projects WHERE MATCH(title, objective, expected_product) "
                + "AGAINST (? IN BOOLEAN MODE) UNION SELECT project_id FROM attachments "
                + "WHERE MATCH(extracted_text) AGAINST (? IN BOOLEAN MODE)", Integer.class, booleanQuery, booleanQuery);
    }

    private List<Integer> api(String keyword) throws Exception {
        String body = mockMvc.perform(adminSearch(keyword)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        List<Integer> ids = new ArrayList<>();
        for (JsonNode node : new ObjectMapper().readTree(body)) {
            ids.add(node.get("id").asInt());
        }
        return ids;
    }

    // ===================== Đo đạc =====================

    private static Quality quality(List<Integer> returned, Set<Integer> relevant) {
        int hit = (int) returned.stream().filter(relevant::contains).count();
        int topK = (int) returned.stream().limit(relevant.size()).filter(relevant::contains).count();
        return new Quality(returned.size(), hit, relevant.size(), topK);
    }

    private static Stats measure(Search search, List<QueryCase> cases, int iterationsPerQuery) throws Exception {
        for (int i = 0; i < Math.max(3, iterationsPerQuery / 10); i++) {
            for (QueryCase queryCase : cases) {
                search.run(queryCase.keyword());
            }
        }
        List<Double> samples = new ArrayList<>();
        for (int i = 0; i < iterationsPerQuery; i++) {
            for (QueryCase queryCase : cases) {
                long start = System.nanoTime();
                search.run(queryCase.keyword());
                samples.add((System.nanoTime() - start) / 1e6);
            }
        }
        return stats(samples);
    }

    private static Stats stats(List<Double> samples) {
        double[] sorted = samples.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        return new Stats(sorted.length, percentile(sorted, 50), percentile(sorted, 95), percentile(sorted, 99),
                Arrays.stream(sorted).average().orElse(0));
    }

    private static double percentile(double[] sorted, double percentile) {
        int index = (int) Math.ceil(percentile / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(index, sorted.length - 1))];
    }

    private String concurrentApi(List<QueryCase> cases, int threads, int totalRequests) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Callable<Double>> tasks = new ArrayList<>();
            for (int i = 0; i < totalRequests; i++) {
                String keyword = cases.get(i % cases.size()).keyword();
                tasks.add(() -> {
                    long start = System.nanoTime();
                    api(keyword);
                    return (System.nanoTime() - start) / 1e6;
                });
            }
            long start = System.nanoTime();
            List<Double> samples = new ArrayList<>();
            for (Future<Double> future : pool.invokeAll(tasks)) {
                samples.add(future.get());
            }
            double seconds = (System.nanoTime() - start) / 1e9;
            return String.format(Locale.ROOT, "| %d | %d | %.2f | %.0f | %.1f |", threads, totalRequests, seconds,
                    totalRequests / seconds, stats(samples).p95());
        } finally {
            pool.shutdownNow();
        }
    }

    private String extractionBenchmark(TestUser leader) throws Exception {
        StringBuilder out = new StringBuilder();
        out.append("| Tài liệu | Kích thước | Ký tự trích được | Trạng thái | Thời gian trích xuất (ms, trung vị 5 lần) |\n");
        out.append("|---|---|---|---|---|\n");
        Path dir = Files.createTempDirectory("qlhs-extract-bench");
        try {
            for (int pages : new int[] { 1, 20, 100 }) {
                Path pdf = dir.resolve("bao-cao-" + pages + "-trang.pdf");
                Files.write(pdf, pdf(pages));
                out.append(extractRow("PDF " + pages + " trang", pdf));
            }
            for (int paragraphs : new int[] { 50, 1_000, 5_000 }) {
                Path docx = dir.resolve("thuyet-minh-" + paragraphs + ".docx");
                Files.write(docx, docxBytes(paragraphs));
                out.append(extractRow("DOCX " + paragraphs + " đoạn", docx));
            }

            // Tải lên qua API: kiểm tra quyền + nhận dạng MIME + ghi đĩa + Tika + MySQL + cập nhật chỉ mục
            Project project = createProject(leader, "De tai do toc do tai len");
            byte[] docx = docxBytes(1_000);
            List<Double> samples = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                MockMultipartFile file = new MockMultipartFile("file", "tl-" + i + ".docx",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document", docx);
                long start = System.nanoTime();
                mockMvc.perform(uploadRequest(leader, project.getId(), file)).andExpect(status().isOk());
                if (i >= 2) {
                    samples.add((System.nanoTime() - start) / 1e6);
                }
            }
            Stats upload = stats(samples);
            out.append(String.format(Locale.ROOT,
                    "\nTải lên DOCX %.0f KB qua API (đầu-cuối, gồm cập nhật chỉ mục 10.000 tài liệu): "
                            + "p50 = %.0f ms, p95 = %.0f ms (%d lần)\n",
                    docx.length / 1024.0, upload.p50(), upload.p95(), upload.runs()));
        } finally {
            deleteChildren(dir);
            Files.deleteIfExists(dir);
        }
        return out.toString();
    }

    private String extractRow(String label, Path file) throws IOException {
        List<Double> samples = new ArrayList<>();
        ExtractionResult result = null;
        for (int i = 0; i < 6; i++) {
            long start = System.nanoTime();
            result = extractorService.extract(file);
            if (i > 0) {
                samples.add((System.nanoTime() - start) / 1e6);
            }
        }
        return String.format(Locale.ROOT, "| %s | %.0f KB | %,d | %s | %.0f |\n", label, Files.size(file) / 1024.0,
                result.text().length(), result.status(), stats(samples).p50());
    }

    private static byte[] pdf(int pages) throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int page = 0; page < pages; page++) {
                PDPage pdPage = new PDPage();
                document.addPage(pdPage);
                try (PDPageContentStream content = new PDPageContentStream(document, pdPage)) {
                    content.beginText();
                    content.setFont(PDType1Font.HELVETICA, 10);
                    content.setLeading(12);
                    content.newLineAtOffset(40, 750);
                    for (int line = 0; line < 55; line++) {
                        content.showText("Trang " + (page + 1) + " dong " + line
                                + ": nghien cuu he thong dien mat troi, luoi dien thong minh va du bao phu tai.");
                        content.newLine();
                    }
                    content.endText();
                }
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] docxBytes(int paragraphs) throws IOException {
        try (XWPFDocument document = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int i = 0; i < paragraphs; i++) {
                document.createParagraph().createRun().setText("Đoạn " + i + ": nghiên cứu ứng dụng trí tuệ nhân tạo "
                        + "trong dự báo phụ tải và vận hành lưới điện thông minh tại Việt Nam.");
            }
            document.write(out);
            return out.toByteArray();
        }
    }

    private static long directorySize(Path directory) throws IOException {
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(Files::isRegularFile).mapToLong(path -> {
                try {
                    return Files.size(path);
                } catch (IOException exception) {
                    return 0;
                }
            }).sum();
        }
    }
}
