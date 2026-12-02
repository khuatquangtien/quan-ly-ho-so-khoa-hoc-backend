package vn.edu.epu.quanlyhoso.attachment.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.apache.tika.Tika;
import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.xml.sax.SAXException;

/**
 * Dịch vụ trích xuất nội dung văn bản từ các tệp tài liệu (PDF, DOCX) bằng Apache Tika.
 */
@Service
public class DocumentTextExtractorService {

    private static final Logger LOGGER = LoggerFactory.getLogger(DocumentTextExtractorService.class);
    private static final int MAX_EXTRACTED_CHARS = 100_000;

    private static final Set<String> ALLOWED_PDF_MIME_TYPES = Set.of(
            "application/pdf"
    );

    private static final Set<String> ALLOWED_DOCX_MIME_TYPES = Set.of(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/x-tika-ooxml",
            "application/zip"
    );

    private final Tika tika = new Tika();
    private final AutoDetectParser parser = new AutoDetectParser();

    /**
     * Nhận diện MIME type thực tế dựa trên nội dung nhị phân của tệp để chống giả mạo đuôi mở rộng.
     */
    public String detectMimeType(InputStream inputStream, String fileName) throws IOException {
        return tika.detect(inputStream, fileName);
    }

    /**
     * Kiểm tra MIME type thực tế có khớp với đuôi tệp PDF hoặc DOCX cho phép hay không.
     */
    public boolean isSupportedDocument(String fileName, String detectedMimeType) {
        if (fileName == null || detectedMimeType == null) {
            return false;
        }
        String lowerName = fileName.toLowerCase();
        String lowerMime = detectedMimeType.toLowerCase();
        if (lowerName.endsWith(".pdf")) {
            return ALLOWED_PDF_MIME_TYPES.contains(lowerMime);
        }
        if (lowerName.endsWith(".docx")) {
            return ALLOWED_DOCX_MIME_TYPES.contains(lowerMime);
        }
        return false;
    }

    /**
     * Trích xuất văn bản từ tệp đã lưu trên ổ đĩa.
     */
    public String extractText(Path filePath) {
        if (filePath == null || !Files.exists(filePath) || !Files.isRegularFile(filePath)) {
            return "";
        }
        try (InputStream inputStream = Files.newInputStream(filePath)) {
            return extractText(inputStream, filePath.getFileName().toString());
        } catch (IOException exception) {
            LOGGER.warn("Không thể đọc tệp để trích xuất văn bản: {}", filePath, exception);
            return "";
        }
    }

    /**
     * Trích xuất văn bản từ luồng InputStream (giới hạn tối đa 100.000 ký tự để bảo vệ bộ nhớ).
     */
    public String extractText(InputStream inputStream, String fileName) {
        if (inputStream == null) {
            return "";
        }
        try {
            BodyContentHandler handler = new BodyContentHandler(MAX_EXTRACTED_CHARS);
            Metadata metadata = new Metadata();
            if (fileName != null) {
                metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);
            }
            ParseContext context = new ParseContext();
            parser.parse(inputStream, handler, metadata, context);
            return sanitizeExtractedText(handler.toString());
        } catch (IOException | SAXException | TikaException exception) {
            LOGGER.warn("Apache Tika không thể trích xuất văn bản từ tệp {}: {}", fileName, exception.getMessage());
            return "";
        }
    }

    private String sanitizeExtractedText(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return "";
        }
        return rawText.replaceAll("\\s+", " ").trim();
    }
}
