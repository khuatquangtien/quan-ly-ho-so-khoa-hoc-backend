package vn.edu.epu.quanlyhoso.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import vn.edu.epu.quanlyhoso.attachment.repository.AttachmentRepository;
import vn.edu.epu.quanlyhoso.attachment.service.DocumentTextExtractorService;
import vn.edu.epu.quanlyhoso.project.entity.Project;
import vn.edu.epu.quanlyhoso.project.enums.ProjectStatus;
import vn.edu.epu.quanlyhoso.project.repository.ProjectRepository;
import vn.edu.epu.quanlyhoso.search.config.LuceneProjectSearchConfig;
import vn.edu.epu.quanlyhoso.search.dto.ProjectSearchCriteria;
import vn.edu.epu.quanlyhoso.search.dto.ProjectSearchIndexRebuildResponse;
import vn.edu.epu.quanlyhoso.search.impl.ProjectSearchIndexServiceImpl;
import vn.edu.epu.quanlyhoso.search.util.ProjectLuceneDocumentMapper;

/**
 * Kiểm thử tích hợp đầy đủ cho toàn bộ vòng đời chỉ mục và tìm kiếm Apache Lucene:
 * lập chỉ mục, cập nhật, xóa, rebuild, tìm không dấu, tìm mờ (fuzzy) và lọc khoảng kinh phí.
 */
public class ProjectSearchIntegrationTest {

    @Test
    public void shouldRebuildIndexAndFindProjectsByUnaccentedVietnameseKeyword() throws IOException {
        List<Project> sampleProjects = List.of(
                createProject(1, "Nghiên cứu trí tuệ nhân tạo nhận diện khuôn mặt", "Xây dựng mô hình AI", "100000000"),
                createProject(2, "Hệ thống lưới điện thông minh tích hợp IoT", "Giám sát điện năng", "250000000"),
                createProject(3, "Phân tích dữ liệu lớn trong thương mại điện tử", "Tối ưu doanh thu", "80000000")
        );

        ProjectSearchIndexServiceImpl service = createIndexService(sampleProjects);
        ProjectSearchIndexRebuildResponse rebuildResponse = service.rebuildIndex();

        assertTrue(rebuildResponse.isSuccess());
        assertEquals(3, rebuildResponse.getIndexedCount());

        ProjectSearchCriteria criteria = new ProjectSearchCriteria();
        criteria.setKeyword("luoi dien thong minh");
        List<Integer> hits = service.searchProjectIds(criteria);

        assertEquals(List.of(2), hits);
    }

    @Test
    public void shouldSupportTypoTolerantFuzzySearch() throws IOException {
        List<Project> sampleProjects = List.of(
                createProject(10, "Nghiên cứu ứng dụng Blockchain bảo mật dữ liệu", "An toàn thông tin", "180000000")
        );
        ProjectSearchIndexServiceImpl service = createIndexService(sampleProjects);
        service.rebuildIndex();

        // Gõ sai chính tả: "blockchian" thay vì "blockchain"
        ProjectSearchCriteria criteria = new ProjectSearchCriteria();
        criteria.setKeyword("blockchian");
        List<Integer> hits = service.searchProjectIds(criteria);

        assertEquals(List.of(10), hits, "Fuzzy Search phải chịu được lỗi gõ sai chính tả");
    }

    @Test
    public void shouldFilterProjectsByBudgetRangeQuery() throws IOException {
        List<Project> sampleProjects = List.of(
                createProject(1, "Đề tài A", "Mục tiêu A", "40000000"),
                createProject(2, "Đề tài B", "Mục tiêu B", "120000000"),
                createProject(3, "Đề tài C", "Mục tiêu C", "300000000")
        );
        ProjectSearchIndexServiceImpl service = createIndexService(sampleProjects);
        service.rebuildIndex();

        ProjectSearchCriteria criteria = new ProjectSearchCriteria();
        criteria.setMinEstimatedBudget(new BigDecimal("100000000"));
        criteria.setMaxEstimatedBudget(new BigDecimal("200000000"));
        List<Integer> hits = service.searchProjectIds(criteria);

        assertEquals(List.of(2), hits, "Range Query chỉ được trả về đề tài có kinh phí từ 100tr đến 200tr");
    }

    @Test
    public void shouldSynchronizeIndexImmediatelyOnUpdateAndDelete() throws IOException {
        Project project = createProject(55, "Hệ thống quản lý thư viện số", "Số hóa sách", "90000000");
        ProjectSearchIndexServiceImpl service = createIndexService(List.of(project));
        service.indexProject(project);

        // 1. Tìm thấy ngay sau khi tạo
        ProjectSearchCriteria initialCriteria = new ProjectSearchCriteria();
        initialCriteria.setKeyword("thu vien so");
        assertEquals(List.of(55), service.searchProjectIds(initialCriteria));

        // 2. Cập nhật tiêu đề -> đồng bộ lại chỉ mục
        project.setTitle("Nền tảng học trực tuyến thông minh");
        service.indexProject(project);

        assertTrue(service.searchProjectIds(initialCriteria).isEmpty(), "Từ khóa cũ không còn khớp sau khi cập nhật");
        ProjectSearchCriteria updatedCriteria = new ProjectSearchCriteria();
        updatedCriteria.setKeyword("hoc truc tuyen");
        assertEquals(List.of(55), service.searchProjectIds(updatedCriteria), "Từ khóa mới phải tìm thấy ngay lập tức");

        // 3. Xóa đề tài -> gỡ khỏi chỉ mục
        service.deleteProject(55);
        assertTrue(service.searchProjectIds(updatedCriteria).isEmpty(), "Đề tài đã xóa phải bị gỡ khỏi chỉ mục");
    }

    private ProjectSearchIndexServiceImpl createIndexService(List<Project> projects) throws IOException {
        Path indexDir = Files.createTempDirectory("epu-lucene-it-");
        ProjectRepository projectRepository = (ProjectRepository) Proxy.newProxyInstance(
                ProjectRepository.class.getClassLoader(),
                new Class<?>[] { ProjectRepository.class },
                (proxy, method, args) -> "findAll".equals(method.getName()) ? projects : List.of());

        AttachmentRepository attachmentRepository = (AttachmentRepository) Proxy.newProxyInstance(
                AttachmentRepository.class.getClassLoader(),
                new Class<?>[] { AttachmentRepository.class },
                (proxy, method, args) -> List.of());

        LuceneProjectSearchConfig config = new LuceneProjectSearchConfig();
        return new ProjectSearchIndexServiceImpl(
                projectRepository,
                attachmentRepository,
                new DocumentTextExtractorService(),
                new ProjectLuceneDocumentMapper(),
                config.projectSearchAnalyzer(),
                indexDir);
    }

    private Project createProject(int id, String title, String objective, String estimatedBudget) {
        Project p = new Project();
        p.setId(id);
        p.setTitle(title);
        p.setObjective(objective);
        p.setExpectedProduct("Sản phẩm thử nghiệm");
        p.setFaculty("Công nghệ Thông tin");
        p.setStatus(ProjectStatus.ONGOING);
        p.setEstimatedBudget(new BigDecimal(estimatedBudget));
        p.setApprovedBudget(new BigDecimal(estimatedBudget));
        return p;
    }
}
