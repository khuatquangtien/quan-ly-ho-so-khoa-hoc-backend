package vn.edu.epu.quanlyhoso.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Date;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import vn.edu.epu.quanlyhoso.project.entity.Project;

/**
 * Đánh giá bảo mật trên hệ thống chạy thật (MySQL thật, toàn bộ chuỗi filter Spring Security).
 * Mỗi test là bằng chứng cho một mục trong báo cáo đánh giá (docs/danh-gia), ánh xạ theo OWASP Top 10 (2021).
 */
class SecurityEvaluationIT extends MySqlIntegrationTestBase {

    /** Khóa mẫu công khai từng được ghi cứng trong application.properties. */
    private static final String PUBLIC_SAMPLE_KEY =
            "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970";

    // ---------- A02 Cryptographic Failures / A07 Identification and Authentication Failures ----------

    @Test
    void tokenForgedWithPreviouslyHardCodedSampleKeyCannotImpersonateAdmin() throws Exception {
        String forged = Jwts.builder()
                .setSubject(admin.account().getUsername())
                .setIssuedAt(new Date())
                .setExpiration(new Date(System.currentTimeMillis() + 3_600_000))
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(PUBLIC_SAMPLE_KEY)), SignatureAlgorithm.HS256)
                .compact();

        mockMvc.perform(get("/api/admin/projects").header("Authorization", "Bearer " + forged))
                .andExpect(status().isForbidden());
        // Token thật của admin vẫn dùng được
        mockMvc.perform(as(admin, get("/api/admin/projects"))).andExpect(status().isOk());
    }

    @Test
    void passwordsAreStoredAsBCryptHashesNeverInPlainText() throws Exception {
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"gv_moi\",\"password\":\"MatKhau@123\",\"email\":\"gv_moi@epu.edu.vn\"}"))
                .andExpect(status().is2xxSuccessful());

        String stored = jdbcTemplate.queryForObject(
                "SELECT password FROM accounts WHERE username = 'gv_moi'", String.class);
        assertThat(stored).startsWith("$2").doesNotContain("MatKhau@123").hasSize(60);
    }

    // ---------- A01 Broken Access Control ----------

    @Test
    void lecturerCannotReachAdminOnlyEndpoints() throws Exception {
        TestUser lecturer = createLecturer("giang_vien");
        mockMvc.perform(as(lecturer, get("/api/admin/projects"))).andExpect(status().isForbidden());
        mockMvc.perform(as(lecturer, post("/api/admin/projects/search-index/rebuild")))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(lecturer, get("/api/accounts"))).andExpect(status().isForbidden());
    }

    @Test
    void lecturerCannotModifyOrDeleteAnotherLecturersProject() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        TestUser attacker = createLecturer("ke_tan_cong");
        Project project = createProject(owner, "De tai cua nguoi khac");

        mockMvc.perform(as(attacker, put("/api/projects/{id}", project.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Bi sua trai phep\",\"objective\":\"x\",\"expectedProduct\":\"x\","
                                + "\"estimatedBudget\":1000000,\"faculty\":\"CNTT\",\"memberIds\":[]}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(attacker, delete("/api/projects/{id}", project.getId())))
                .andExpect(status().isForbidden());

        assertThat(projectRepository.findById(project.getId()))
                .get().extracting(Project::getTitle).isEqualTo("De tai cua nguoi khac");
    }

    // ---------- A03 Injection ----------

    @Test
    void sqlAndLuceneSyntaxInSearchKeywordIsTreatedAsPlainText() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        createProject(owner, "Nang luong tai tao");
        createProject(owner, "Tri tue nhan tao");

        for (String payload : List.of("' OR '1'='1", "x' OR 1=1 -- ", "'; DROP TABLE projects; --",
                "*:*", "title:*", "objective:[* TO *]", "%", "_")) {
            mockMvc.perform(adminSearch(payload))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(0));
        }
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM projects", Integer.class)).isEqualTo(2);
    }

    // ---------- A04 Insecure Design / A08 Software and Data Integrity: tệp tải lên ----------

    @Test
    void pathTraversalInUploadedFileNameCannotEscapeUploadDirectory() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai tai tep");
        MockMultipartFile source = docx("x.docx", "Noi dung minh chung");
        MockMultipartFile traversal = new MockMultipartFile("file", "../../../../evil.docx",
                source.getContentType(), source.getBytes());

        mockMvc.perform(uploadRequest(owner, project.getId(), traversal))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileName").value("evil.docx"));

        assertThat(storedFiles()).hasSize(1)
                .allSatisfy(path -> assertThat(path.toAbsolutePath().normalize())
                        .startsWith(UPLOAD_DIR.toAbsolutePath().normalize()));
        assertThat(Files.exists(UPLOAD_DIR.getParent().resolve("evil.docx"))).isFalse();
    }

    @Test
    void executableDisguisedAsDocumentIsRejectedByContentSniffing() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai tep gia");
        byte[] windowsExecutable = new byte[512];
        windowsExecutable[0] = 'M';
        windowsExecutable[1] = 'Z';
        MockMultipartFile disguised = new MockMultipartFile("file", "bao-cao.pdf", "application/pdf",
                windowsExecutable);
        MockMultipartFile script = new MockMultipartFile("file", "bao-cao.docx", "application/octet-stream",
                "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(uploadRequest(owner, project.getId(), disguised)).andExpect(status().isBadRequest());
        mockMvc.perform(uploadRequest(owner, project.getId(), script)).andExpect(status().isBadRequest());
        assertThat(storedFiles()).isEmpty();
        assertThat(attachmentRows()).isZero();
    }

    // ---------- A05 Security Misconfiguration ----------

    @Test
    void errorResponsesDoNotLeakStackTracesOrInternalClassNames() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        for (MvcResult result : new MvcResult[] {
                mockMvc.perform(as(owner, get("/api/attachments/khong-phai-so"))).andReturn(),
                mockMvc.perform(as(admin, get("/api/projects/999999"))).andReturn(),
                mockMvc.perform(as(admin, get("/api/admin/projects").param("minEstimatedBudget", "abc"))).andReturn(),
                mockMvc.perform(multipart("/api/attachments/upload")
                        .header("Authorization", "Bearer " + owner.token())).andReturn() }) {
            String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertThat(result.getResponse().getStatus()).isBetween(400, 499);
            assertThat(body).doesNotContain("Exception", "at vn.edu", "at org.springframework", "SQL", "hibernate");
        }
    }

    @Test
    void corsAllowsOnlyConfiguredOrigins() throws Exception {
        mockMvc.perform(options("/api/projects/me")
                        .header("Origin", "https://evil.example.com")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isForbidden());

        mockMvc.perform(options("/api/projects/me")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
    }

    @Test
    void anonymousRequestsToProtectedApisAreRejected() throws Exception {
        for (String url : List.of("/api/projects/me", "/api/papers/me", "/api/notifications/me",
                "/api/dashboard", "/api/councils", "/api/admin/projects")) {
            int status = mockMvc.perform(get(url)).andReturn().getResponse().getStatus();
            assertThat(status).as(url).isIn(401, 403);
        }
    }
}
