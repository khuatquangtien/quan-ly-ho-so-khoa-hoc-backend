package vn.edu.epu.quanlyhoso.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import vn.edu.epu.quanlyhoso.project.entity.Project;

/**
 * Kiểm thử nhiều request đồng thời qua HTTP trên MySQL + Lucene thật.
 */
class ConcurrencyIT extends MySqlIntegrationTestBase {

    // Từ khóa dài, khác nhau rõ rệt để tìm kiếm mờ (fuzzy) không khớp chéo giữa các đề tài.
    private static final String[] KEYWORDS = {
            "photovoltaic", "transformer", "blockchain", "cryptography",
            "hydropower", "microcontroller", "geothermal", "superconductor"
    };

    @Test
    void parallelUploadsToDifferentProjectsAreAllStoredAndIndexedWithoutLostUpdates() throws Exception {
        List<Project> projects = new ArrayList<>();
        List<MockHttpServletRequestBuilder> requests = new ArrayList<>();
        for (int i = 0; i < KEYWORDS.length; i++) {
            TestUser owner = createLecturer("chu_nhiem_" + i);
            Project project = createProject(owner, "De tai song song " + i);
            projects.add(project);
            requests.add(uploadRequest(owner, project.getId(),
                    docx("tep-" + i + ".docx", "Nghiên cứu ứng dụng " + KEYWORDS[i])));
        }

        List<Integer> statuses = runConcurrently(requests);

        assertThat(statuses).allMatch(code -> code == 200);
        assertThat(attachmentRows()).isEqualTo(KEYWORDS.length);
        assertThat(storedFiles()).hasSize(KEYWORDS.length);
        // Trước khi sửa: các IndexWriter mở đồng thời gây LockObtainFailedException -> mất cập nhật chỉ mục.
        for (int i = 0; i < KEYWORDS.length; i++) {
            assertThat(luceneSearch(KEYWORDS[i]))
                    .as("Đề tài có từ khóa '%s' phải có trong chỉ mục", KEYWORDS[i])
                    .containsExactly(projects.get(i).getId());
        }
    }

    @Test
    void parallelUploadsToSameProjectAreAllPersistedAndSearchable() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai nhieu tep");
        List<MockHttpServletRequestBuilder> requests = new ArrayList<>();
        for (int i = 0; i < KEYWORDS.length; i++) {
            requests.add(uploadRequest(owner, project.getId(), docx("tep-" + i + ".docx", KEYWORDS[i])));
        }

        List<Integer> statuses = runConcurrently(requests);

        assertThat(statuses).allMatch(code -> code == 200);
        assertThat(attachmentRows()).isEqualTo(KEYWORDS.length);
        assertThat(storedFiles()).hasSize(KEYWORDS.length);
        for (String keyword : KEYWORDS) {
            assertThat(luceneSearch(keyword)).containsExactly(project.getId());
        }
    }

    @Test
    void concurrentRegistrationsWithSameUsernameCreateExactlyOneAccount() throws Exception {
        List<MockHttpServletRequestBuilder> requests = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            requests.add(post("/api/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"username\":\"trung_ten\",\"password\":\"MatKhau@123\",\"email\":\"gv" + i
                            + "@epu.edu.vn\"}"));
        }

        List<Integer> statuses = runConcurrently(requests);

        // Ràng buộc UNIQUE của MySQL thật là chốt chặn cuối: đúng 1 thành công, còn lại lỗi nghiệp vụ 400.
        assertThat(statuses.stream().filter(code -> code == 200).count()).isEqualTo(1);
        assertThat(statuses.stream().filter(code -> code == 400).count()).isEqualTo(5);
        Long accounts = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM accounts WHERE username = 'trung_ten'", Long.class);
        assertThat(accounts).isEqualTo(1);
    }

    /** Gửi tất cả request cùng lúc (chờ một tín hiệu xuất phát chung) và trả về mã HTTP theo thứ tự. */
    private List<Integer> runConcurrently(List<MockHttpServletRequestBuilder> requests) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(requests.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (MockHttpServletRequestBuilder request : requests) {
                Callable<Integer> call = () -> {
                    start.await();
                    return mockMvc.perform(request).andReturn().getResponse().getStatus();
                };
                futures.add(pool.submit(call));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : futures) {
                statuses.add(future.get(120, TimeUnit.SECONDS));
            }
            return statuses;
        } finally {
            pool.shutdownNow();
        }
    }
}
