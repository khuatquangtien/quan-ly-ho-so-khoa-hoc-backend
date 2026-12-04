package vn.edu.epu.quanlyhoso.search.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import vn.edu.epu.quanlyhoso.search.ProjectSearchIndexService;

/**
 * Khi ứng dụng khởi động: nếu chỉ mục Lucene bị thiếu (volume mới, bị xóa), hỏng hoặc lệch số lượng
 * so với MySQL thì tự dựng lại, không cần admin gọi API rebuild thủ công.
 * Lỗi ở bước này không làm sập ứng dụng: tìm kiếm vẫn tự phục hồi lúc chạy hoặc dùng MySQL thay thế.
 */
@Component
@ConditionalOnProperty(name = "app.lucene.verify-on-startup", havingValue = "true", matchIfMissing = true)
public class LuceneIndexStartupVerifier {

    private static final Logger LOGGER = LoggerFactory.getLogger(LuceneIndexStartupVerifier.class);

    private final ProjectSearchIndexService projectSearchIndexService;

    public LuceneIndexStartupVerifier(ProjectSearchIndexService projectSearchIndexService) {
        this.projectSearchIndexService = projectSearchIndexService;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void verifyIndexOnStartup() {
        try {
            projectSearchIndexService.verifyAndRepairIndex();
        } catch (RuntimeException exception) {
            LOGGER.error("Could not verify/repair project search index on startup", exception);
        }
    }
}
