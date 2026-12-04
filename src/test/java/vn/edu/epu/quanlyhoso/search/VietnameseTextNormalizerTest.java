package vn.edu.epu.quanlyhoso.search;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import vn.edu.epu.quanlyhoso.search.util.VietnameseTextNormalizer;

/**
 * Kiểm thử đơn vị cho bộ chuẩn hóa tiếng Việt (VietnameseTextNormalizer).
 */
public class VietnameseTextNormalizerTest {

    @Test
    public void shouldRemoveVietnameseAccentsAndConvertD() {
        String input = "Nghiên cứu Hệ thống Quản lý Hồ sơ Khoa học tại Đại học Điện lực";
        String expected = "nghien cuu he thong quan ly ho so khoa hoc tai dai hoc dien luc";
        assertEquals(expected, VietnameseTextNormalizer.normalize(input));
    }

    @Test
    public void shouldHandleLowerAndUpperCaseDWithStroke() {
        assertEquals("de tai dien luc dong bo du lieu",
                VietnameseTextNormalizer.normalize("Đề tài ĐIỆN lực đồng bộ dữ liệu"));
    }

    @Test
    public void shouldCollapseExtraWhitespaceAndTrim() {
        assertEquals("tri tue nhan tao 2026",
                VietnameseTextNormalizer.normalize("   Trí   tuệ\t nhân\n tạo   2026  "));
    }

    @Test
    public void shouldReturnEmptyStringForNullOrBlank() {
        assertEquals("", VietnameseTextNormalizer.normalize(null));
        assertEquals("", VietnameseTextNormalizer.normalize("   "));
    }
}
