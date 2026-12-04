package vn.edu.epu.quanlyhoso.attachment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import vn.edu.epu.quanlyhoso.attachment.entity.ExtractionStatus;
import vn.edu.epu.quanlyhoso.attachment.service.DocumentTextExtractorService;
import vn.edu.epu.quanlyhoso.attachment.service.ExtractionLimits;
import vn.edu.epu.quanlyhoso.attachment.service.ExtractionResult;

/**
 * Kiểm thử đơn vị cho DocumentTextExtractorService: các trường hợp biên và tệp độc hại.
 */
public class DocumentTextExtractorServiceTest {

    @TempDir
    Path tempDir;

    private static ExtractionLimits limits(int maxChars, int maxPages, long maxDocxBytes, long timeoutMs) {
        return new ExtractionLimits(maxChars, maxPages, maxDocxBytes, 5_000, 100, timeoutMs, false, "vie+eng");
    }

    @Test
    public void shouldExtractNormalPdfSuccessfully() throws IOException {
        Path pdf = createTextPdf(tempDir.resolve("ok.pdf"), 1, "Smart grid anomaly detection");
        ExtractionResult result = new DocumentTextExtractorService().extract(pdf);

        assertEquals(ExtractionStatus.SUCCESS, result.status());
        assertTrue(result.text().contains("Smart grid anomaly detection"));
        assertTrue(result.isAcceptable());
    }

    @Test
    public void shouldRejectEmptyFileInsteadOfReturningEmptyText() throws IOException {
        Path empty = Files.createFile(tempDir.resolve("empty.pdf"));
        ExtractionResult result = new DocumentTextExtractorService().extract(empty);

        assertEquals(ExtractionStatus.REJECTED, result.status());
        assertFalse(result.isAcceptable(), "Tệp rỗng không được coi là tệp hợp lệ");
    }

    @Test
    public void shouldReportFailureForMissingFile() {
        ExtractionResult result = new DocumentTextExtractorService().extract(tempDir.resolve("khong-ton-tai.pdf"));
        assertEquals(ExtractionStatus.FAILED, result.status());
        assertFalse(result.isAcceptable());
    }

    @Test
    public void shouldReportFailureForCorruptedPdf() throws IOException {
        Path corrupt = tempDir.resolve("corrupt.pdf");
        Files.write(corrupt, "%PDF-1.7\n1 0 obj << /Type /Catalog ... rác không hợp lệ".getBytes(StandardCharsets.UTF_8));

        ExtractionResult result = new DocumentTextExtractorService().extract(corrupt);

        assertEquals(ExtractionStatus.FAILED, result.status(), "PDF hỏng phải báo FAILED, không trả chuỗi rỗng");
        assertFalse(result.isAcceptable());
        assertTrue(result.message() != null && !result.message().isBlank());
    }

    @Test
    public void shouldRejectPdfExceedingPageLimit() throws IOException {
        Path pdf = createTextPdf(tempDir.resolve("many-pages.pdf"), 6, "page");
        DocumentTextExtractorService extractor = new DocumentTextExtractorService(limits(100_000, 5, 100L << 20, 30_000));

        ExtractionResult result = extractor.extract(pdf);

        assertEquals(ExtractionStatus.REJECTED, result.status());
        assertTrue(result.message().contains("6 trang"));
    }

    @Test
    public void shouldRejectDocxZipBomb() throws IOException {
        // 20 MB số 0 nén lại chỉ còn ~20 KB (tỉ lệ ~1000:1) -> dấu hiệu ZIP bomb.
        Path bomb = tempDir.resolve("bomb.docx");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(bomb))) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write("<Types/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            byte[] zeros = new byte[1 << 20];
            for (int i = 0; i < 20; i++) {
                zip.write(zeros);
            }
            zip.closeEntry();
        }

        ExtractionResult result = new DocumentTextExtractorService().extract(bomb);

        assertEquals(ExtractionStatus.REJECTED, result.status());
        assertTrue(result.message().contains("ZIP bomb"));
    }

    @Test
    public void shouldRejectDocxExceedingUncompressedSizeLimit() throws IOException {
        Path docx = createDocx(tempDir.resolve("large.docx"), "Nội dung ".repeat(20_000));
        // Giới hạn giải nén 10 KB: tài liệu thật vẫn vượt ngưỡng.
        DocumentTextExtractorService extractor = new DocumentTextExtractorService(limits(100_000, 500, 10 * 1024, 30_000));

        ExtractionResult result = extractor.extract(docx);

        assertEquals(ExtractionStatus.REJECTED, result.status());
    }

    @Test
    public void shouldFailForAbnormalDocxWithoutMainDocumentPart() throws IOException {
        Path abnormal = tempDir.resolve("abnormal.docx");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(abnormal))) {
            zip.putNextEntry(new ZipEntry("readme.txt"));
            zip.write("khong phai docx".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }

        ExtractionResult result = new DocumentTextExtractorService().extract(abnormal);

        assertEquals(ExtractionStatus.FAILED, result.status());
        assertTrue(result.message().contains("word/document.xml"));
    }

    @Test
    public void shouldFailForRandomBytesNamedDocx() throws IOException {
        Path garbage = tempDir.resolve("garbage.docx");
        Files.write(garbage, "day khong phai la tep zip".getBytes(StandardCharsets.UTF_8));

        ExtractionResult result = new DocumentTextExtractorService().extract(garbage);

        assertEquals(ExtractionStatus.FAILED, result.status());
    }

    @Test
    public void shouldKeepPartialTextWhenContentExceedsCharacterLimit() throws IOException {
        // Hồi quy: trước đây vượt giới hạn ký tự -> Tika ném WriteLimitReached -> toàn bộ nội dung bị mất.
        Path docx = createDocx(tempDir.resolve("long.docx"), "nghien cuu luoi dien ".repeat(200));
        DocumentTextExtractorService extractor = new DocumentTextExtractorService(limits(500, 500, 100L << 20, 30_000));

        ExtractionResult result = extractor.extract(docx);

        assertEquals(ExtractionStatus.TRUNCATED, result.status());
        assertTrue(result.hasText(), "Phải giữ phần nội dung đã đọc được");
        assertTrue(result.text().length() <= 500);
        assertTrue(result.text().startsWith("nghien cuu luoi dien"));
        assertTrue(result.isAcceptable());
    }

    @Test
    public void shouldMarkScannedPdfWithoutTextLayerAsNeedingOcr() throws IOException {
        Path scanned = tempDir.resolve("scan.pdf");
        try (PDDocument pdf = new PDDocument()) {
            pdf.addPage(new PDPage()); // trang không có lớp văn bản, giống bản scan chỉ chứa ảnh
            pdf.save(scanned.toFile());
        }

        ExtractionResult result = new DocumentTextExtractorService().extract(scanned);

        assertEquals(ExtractionStatus.NO_TEXT, result.status());
        assertTrue(result.isAcceptable(), "PDF scan là tệp hợp lệ, chỉ là chưa có chữ");
        assertTrue(result.message().contains("OCR"));
    }

    @Test
    public void shouldTimeOutLongRunningExtraction() throws IOException {
        // Luồng trích xuất bị bỏ dở có thể còn giữ tệp một lúc (Windows khóa tệp đang mở),
        // nên dùng thư mục tạm riêng thay vì @TempDir để JUnit không lỗi khi dọn dẹp.
        Path ownDir = Files.createTempDirectory("extract-timeout-");
        ownDir.toFile().deleteOnExit();
        Path pdf = createTextPdf(ownDir.resolve("slow.pdf"), 30, "timeout check");
        pdf.toFile().deleteOnExit();
        DocumentTextExtractorService extractor = new DocumentTextExtractorService(limits(100_000, 500, 100L << 20, 1));

        ExtractionResult result = extractor.extract(pdf);

        assertEquals(ExtractionStatus.TIMEOUT, result.status());
        assertFalse(result.isAcceptable());
    }

    private static Path createTextPdf(Path target, int pages, String text) throws IOException {
        try (PDDocument pdf = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage();
                pdf.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(pdf, page)) {
                    content.beginText();
                    content.setFont(PDType1Font.HELVETICA, 12);
                    content.newLineAtOffset(50, 700);
                    content.showText(text + " " + (i + 1));
                    content.endText();
                }
            }
            pdf.save(target.toFile());
        }
        return target;
    }

    private static Path createDocx(Path target, String text) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(); OutputStream out = new FileOutputStream(target.toFile())) {
            doc.createParagraph().createRun().setText(text);
            doc.write(out);
        }
        return target;
    }
}
