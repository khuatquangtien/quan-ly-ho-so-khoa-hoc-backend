package vn.edu.epu.quanlyhoso.common.utils;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Gắn thao tác ngoài CSDL (xóa tệp, cập nhật chỉ mục Lucene...) vào vòng đời transaction,
 * để hệ thống tệp và CSDL không lệch nhau khi transaction commit hoặc rollback.
 */
public final class TransactionCallbacks {

    private TransactionCallbacks() {
    }

    /** Chạy sau khi transaction commit thành công; nếu không có transaction thì chạy ngay. */
    public static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    /** Chạy khi transaction bị rollback (kể cả lỗi lúc commit); không có transaction thì bỏ qua. */
    public static void afterRollback(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        action.run();
                    }
                }
            });
        }
    }
}
