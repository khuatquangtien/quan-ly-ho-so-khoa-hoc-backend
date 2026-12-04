package vn.edu.epu.quanlyhoso.it;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

import vn.edu.epu.quanlyhoso.attachment.repository.AttachmentRepository;
import vn.edu.epu.quanlyhoso.auth.entity.Account;
import vn.edu.epu.quanlyhoso.auth.entity.Role;
import vn.edu.epu.quanlyhoso.auth.repository.AccountRepository;
import vn.edu.epu.quanlyhoso.auth.repository.RoleRepository;
import vn.edu.epu.quanlyhoso.auth.service.JwtService;
import vn.edu.epu.quanlyhoso.lecturer.entity.Lecturer;
import vn.edu.epu.quanlyhoso.lecturer.repository.LecturerRepository;
import vn.edu.epu.quanlyhoso.project.entity.Project;
import vn.edu.epu.quanlyhoso.project.enums.ProjectStatus;
import vn.edu.epu.quanlyhoso.project.repository.ProjectRepository;
import vn.edu.epu.quanlyhoso.search.ProjectSearchIndexService;
import vn.edu.epu.quanlyhoso.search.dto.ProjectSearchCriteria;

/**
 * Nền cho kiểm thử tích hợp toàn chuỗi: HTTP (MockMvc + JWT thật + Spring Security)
 * → Service → hệ thống tệp → <b>MySQL 8 thật</b> (Testcontainers) → Apache Tika → Apache Lucene.
 *
 * <p>Container MySQL dùng chung cho mọi lớp kiểm thử (singleton) để Spring tái sử dụng context.
 * Redis được trỏ tới một cổng không có dịch vụ để xác minh hệ thống vẫn chạy khi Redis sự cố.
 * Khi máy không có Docker, các kiểm thử này được bỏ qua (không báo lỗi).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
@ExtendWith(MySqlIntegrationTestBase.CleanupOnFailure.class)
public abstract class MySqlIntegrationTestBase {

    protected static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.36")
            .withDatabaseName("quan_ly_ho_so_test")
            .withUsername("test")
            .withPassword("test")
            .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_unicode_ci",
                    "--log-bin-trust-function-creators=1");

    protected static final Path UPLOAD_DIR;
    protected static final Path INDEX_DIR;

    static {
        try {
            Path root = Files.createTempDirectory("qlhs-it-");
            UPLOAD_DIR = root.resolve("uploads");
            INDEX_DIR = root.resolve("lucene");
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        if (!MYSQL.isRunning()) {
            MYSQL.start();
        }
        // socketTimeout: khi MySQL treo, truy vấn thất bại sau vài giây thay vì chờ vô hạn.
        registry.add("spring.datasource.url", () -> MYSQL.getJdbcUrl()
                + "?useUnicode=true&characterEncoding=UTF-8&connectTimeout=3000&socketTimeout=5000");
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.hikari.connection-timeout", () -> "3000");
        registry.add("spring.datasource.hikari.validation-timeout", () -> "1000");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "update");
        registry.add("spring.jpa.show-sql", () -> "false");
        registry.add("app.upload-dir", UPLOAD_DIR::toString);
        registry.add("app.lucene.project-index-path", INDEX_DIR::toString);
        // Redis cố ý không chạy: cổng không có dịch vụ.
        registry.add("spring.data.redis.port", () -> "6399");
        registry.add("spring.data.redis.connect-timeout", () -> "500ms");
        registry.add("spring.data.redis.timeout", () -> "500ms");
        registry.add("logging.level.org.springframework.security", () -> "WARN");
        registry.add("logging.level.org.springframework.web", () -> "WARN");
    }

    @Autowired
    protected MockMvc mockMvc;
    @Autowired
    protected JdbcTemplate jdbcTemplate;
    @Autowired
    protected JwtService jwtService;
    @Autowired
    protected PasswordEncoder passwordEncoder;
    @Autowired
    protected RoleRepository roleRepository;
    @Autowired
    protected AccountRepository accountRepository;
    @Autowired
    protected LecturerRepository lecturerRepository;
    @Autowired
    protected ProjectRepository projectRepository;
    @Autowired
    protected AttachmentRepository attachmentRepository;
    @Autowired
    protected ProjectSearchIndexService projectSearchIndexService;

    protected TestUser admin;

    @BeforeEach
    void resetState() throws IOException {
        truncateAllTables();
        deleteChildren(UPLOAD_DIR);
        Files.createDirectories(UPLOAD_DIR);
        roleRepository.save(role("ADMIN"));
        roleRepository.save(role("LECTURER"));
        admin = createUser("admin_it", "ADMIN", false);
        projectSearchIndexService.rebuildIndex();
    }

    // ===================== Dữ liệu kiểm thử =====================

    protected record TestUser(Account account, Lecturer lecturer, String token) {
        public Integer lecturerId() {
            return lecturer == null ? null : lecturer.getId();
        }
    }

    protected TestUser createLecturer(String username) {
        return createUser(username, "LECTURER", true);
    }

    protected TestUser createUser(String username, String roleName, boolean withLecturerProfile) {
        Account account = new Account();
        account.setUsername(username);
        account.setEmail(username + "@epu.edu.vn");
        account.setPassword(passwordEncoder.encode("MatKhau@123"));
        account.setRole(roleRepository.findByRoleName(roleName).orElseThrow());
        account.setIsActive(true);
        account = accountRepository.save(account);

        Lecturer lecturer = null;
        if (withLecturerProfile) {
            lecturer = new Lecturer();
            lecturer.setAccount(account);
            lecturer.setFullName("Giảng viên " + username);
            lecturer.setFaculty("Công nghệ Thông tin");
            lecturer = lecturerRepository.save(lecturer);
        }
        return new TestUser(account, lecturer, jwtService.generateToken(account));
    }

    protected Project createProject(TestUser leader, String title) {
        Project project = new Project();
        project.setTitle(title);
        project.setObjective("Muc tieu " + title);
        project.setExpectedProduct("San pham " + title);
        project.setFaculty("Công nghệ Thông tin");
        project.setStatus(ProjectStatus.PENDING);
        project.setEstimatedBudget(new BigDecimal("50000000"));
        project.setLeader(leader.lecturer());
        project = projectRepository.save(project);
        projectSearchIndexService.indexProject(project);
        return project;
    }

    // ===================== HTTP =====================

    protected MockHttpServletRequestBuilder as(TestUser user, MockHttpServletRequestBuilder request) {
        return request.header("Authorization", "Bearer " + user.token());
    }

    protected MockHttpServletRequestBuilder uploadRequest(TestUser user, Integer projectId, MockMultipartFile file) {
        return as(user, multipart("/api/attachments/upload")
                .file(file)
                .param("fileType", "PROJECT_PROPOSAL")
                .param("projectId", String.valueOf(projectId)));
    }

    protected MockHttpServletRequestBuilder adminSearch(String keyword) {
        return as(admin, get("/api/admin/projects").param("keyword", keyword));
    }

    protected List<Integer> luceneSearch(String keyword) {
        ProjectSearchCriteria criteria = new ProjectSearchCriteria();
        criteria.setKeyword(keyword);
        return projectSearchIndexService.searchProjectIds(criteria);
    }

    // ===================== Tệp =====================

    protected static MockMultipartFile docx(String fileName, String... paragraphs) {
        try (XWPFDocument document = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String paragraph : paragraphs) {
                document.createParagraph().createRun().setText(paragraph);
            }
            document.write(out);
            return new MockMultipartFile("file", fileName,
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document", out.toByteArray());
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    protected static List<Path> storedFiles() {
        if (!Files.isDirectory(UPLOAD_DIR)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(UPLOAD_DIR)) {
            return files.toList();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    protected long attachmentRows() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM attachments", Long.class);
        return count == null ? 0 : count;
    }

    // ===================== Dọn dẹp =====================

    private void truncateAllTables() {
        List<String> tables = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()"
                        + " AND table_type = 'BASE TABLE'", String.class);
        jdbcTemplate.execute("SET FOREIGN_KEY_CHECKS = 0");
        for (String table : tables) {
            jdbcTemplate.execute("TRUNCATE TABLE `" + table + "`");
        }
        jdbcTemplate.execute("SET FOREIGN_KEY_CHECKS = 1");
    }

    protected static void deleteChildren(Path directory) throws IOException {
        if (Files.isRegularFile(directory)) {
            Files.delete(directory);
            return;
        }
        if (!Files.isDirectory(directory)) {
            return;
        }
        List<Path> children = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            files.forEach(children::add);
        }
        for (Path child : children) {
            deleteChildren(child);
            Files.deleteIfExists(child);
        }
    }

    private static Role role(String name) {
        Role role = new Role();
        role.setRoleName(name);
        return role;
    }

    /** Đảm bảo MySQL không bị để ở trạng thái tạm dừng nếu một kiểm thử sự cố thất bại giữa chừng. */
    static class CleanupOnFailure implements org.junit.jupiter.api.extension.AfterEachCallback {
        @Override
        public void afterEach(org.junit.jupiter.api.extension.ExtensionContext context) {
            if (MYSQL.isRunning() && isPaused()) {
                MYSQL.getDockerClient().unpauseContainerCmd(MYSQL.getContainerId()).exec();
            }
        }

        private static boolean isPaused() {
            Boolean paused = MYSQL.getDockerClient().inspectContainerCmd(MYSQL.getContainerId())
                    .exec().getState().getPaused();
            return Boolean.TRUE.equals(paused);
        }
    }
}
