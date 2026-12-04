package vn.edu.epu.quanlyhoso.messaging.handler;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import vn.edu.epu.quanlyhoso.messaging.event.SearchIndexEvent;
import vn.edu.epu.quanlyhoso.project.repository.ProjectRepository;
import vn.edu.epu.quanlyhoso.search.ProjectSearchIndexService;

/**
 * Áp dụng sự kiện vào chỉ mục Lucene. Đọc trạng thái mới nhất từ MySQL nên xử lý lặp lại vẫn an toàn.
 */
@Component
public class SearchIndexEventHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(SearchIndexEventHandler.class);

    private final ProjectRepository projectRepository;
    private final ProjectSearchIndexService projectSearchIndexService;

    public SearchIndexEventHandler(ProjectRepository projectRepository,
            ProjectSearchIndexService projectSearchIndexService) {
        this.projectRepository = projectRepository;
        this.projectSearchIndexService = projectSearchIndexService;
    }

    /** Ném lỗi khi thất bại, để RabbitMQ retry rồi chuyển sang DLQ. */
    public void handle(SearchIndexEvent event) {
        if (event == null || event.projectId() == null || event.action() == null) {
            throw new IllegalArgumentException("Invalid search index event: " + event);
        }
        if (event.action() == SearchIndexEvent.Action.DELETE) {
            projectSearchIndexService.deleteProject(event.projectId());
            return;
        }
        projectRepository.findById(event.projectId()).ifPresentOrElse(
                projectSearchIndexService::indexProject,
                // Đề tài đã bị xóa trước khi sự kiện được xử lý -> đảm bảo không còn trong chỉ mục.
                () -> projectSearchIndexService.deleteProject(event.projectId()));
    }

    /** Dùng cho xử lý đồng bộ: lỗi chỉ mục không được làm hỏng thao tác nghiệp vụ đã commit. */
    public void handleSafely(SearchIndexEvent event) {
        try {
            handle(event);
        } catch (RuntimeException exception) {
            LOGGER.warn("Không thể đồng bộ chỉ mục tìm kiếm cho sự kiện {}: {}", event, exception.getMessage());
        }
    }
}
