package vn.edu.epu.quanlyhoso;

import java.lang.reflect.Method;
import java.util.List;
import org.junit.jupiter.api.Test;

import vn.edu.epu.quanlyhoso.attachment.AttachmentAccessServiceTest;
import vn.edu.epu.quanlyhoso.attachment.AttachmentServiceTest;
import vn.edu.epu.quanlyhoso.attachment.DocumentTextExtractorServiceTest;
import vn.edu.epu.quanlyhoso.auth.AuthAndSecurityUnitTest;
import vn.edu.epu.quanlyhoso.search.DocumentExtractionAndSearchTest;
import vn.edu.epu.quanlyhoso.search.ProjectLuceneDocumentMapperTest;
import vn.edu.epu.quanlyhoso.search.ProjectSearchIntegrationTest;
import vn.edu.epu.quanlyhoso.search.VietnameseTextNormalizerTest;

/**
 * Bộ chạy kiểm thử tổng hợp (Unit Tests + Integration Tests) không phụ thuộc database ngoài.
 */
public class TestSuiteRunner {

    public static void main(String[] args) throws Exception {
        List<Class<?>> testClasses = List.of(
                VietnameseTextNormalizerTest.class,
                ProjectLuceneDocumentMapperTest.class,
                AuthAndSecurityUnitTest.class,
                DocumentTextExtractorServiceTest.class,
                AttachmentAccessServiceTest.class,
                AttachmentServiceTest.class,
                DocumentExtractionAndSearchTest.class,
                ProjectSearchIntegrationTest.class
        );

        int total = 0;
        int passed = 0;
        int failed = 0;

        System.out.println("=========================================================================");
        System.out.println("      CHẠY BỘ KIỂM THỬ ĐƠN VỊ & TÍCH HỢP (UNIT & INTEGRATION TESTS)      ");
        System.out.println("=========================================================================");

        for (Class<?> testClass : testClasses) {
            System.out.println("\n[" + testClass.getSimpleName() + "]");
            for (Method method : testClass.getDeclaredMethods()) {
                if (method.isAnnotationPresent(Test.class)) {
                    total++;
                    long start = System.nanoTime();
                    try {
                        Object instance = testClass.getDeclaredConstructor().newInstance();
                        method.invoke(instance);
                        double elapsedMs = (System.nanoTime() - start) / 1_000_000.0;
                        passed++;
                        System.out.printf("  [PASS] %-58s (%6.1f ms)%n", method.getName(), elapsedMs);
                    } catch (Throwable t) {
                        failed++;
                        Throwable cause = t.getCause() != null ? t.getCause() : t;
                        System.out.printf("  [FAIL] %-58s -> %s%n", method.getName(), cause.getMessage());
                    }
                }
            }
        }

        System.out.println("\n=========================================================================");
        System.out.printf("  TỔNG KẾT: %d/%d PASS | %d FAIL%n", passed, total, failed);
        System.out.println("=========================================================================");
        if (failed > 0) {
            System.exit(1);
        }
    }
}
