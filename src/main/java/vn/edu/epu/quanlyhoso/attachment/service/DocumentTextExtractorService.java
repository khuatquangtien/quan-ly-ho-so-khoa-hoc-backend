package vn.edu.epu.quanlyhoso.attachment.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.tika.Tika;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.WriteLimitReachedException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.ocr.TesseractOCRConfig;
import org.apache.tika.parser.pdf.PDFParserConfig;
import org.apache.tika.sax.BodyContentHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.xml.sax.SAXException;

/**
 * Dịch vụ trích xuất nội dung văn bản từ tệp PDF/DOCX bằng Apache Tika.
 *
 * <p>Các lớp bảo vệ tài nguyên:
 * <ul>
 *   <li>PDF: giới hạn số trang (kiểm tra trước bằng PDFBox, đệm qua tệp tạm thay vì RAM).</li>
 *   <li>DOCX: giải nén thử theo luồng, giới hạn tổng dung lượng giải nén, số mục và tỉ lệ nén (chống ZIP bomb).</li>
 *   <li>Giới hạn số ký tự lưu trữ (nội dung dài được cắt, không bị mất toàn bộ).</li>
 *   <li>Giới hạn thời gian xử lý và số tác vụ trích xuất chạy đồng thời.</li>
 * </ul>
 * Lỗi không bị nuốt thành chuỗi rỗng: mọi trường hợp trả về {@link ExtractionResult} có trạng thái rõ ràng.
 */
@Service
public class DocumentTextExtractorService {

    private static final Logger LOGGER = LoggerFactory.getLogger(DocumentTextExtractorService.class);
    private static final String DOCX_MAIN_PART = "word/document.xml";
    private static final int MAX_CONCURRENT_EXTRACTIONS = Math.max(2, Runtime.getRuntime().availableProcessors());

    private static final Set<String> ALLOWED_PDF_MIME_TYPES = Set.of("application/pdf");
    private static final Set<String> ALLOWED_DOCX_MIME_TYPES = Set.of(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/x-tika-ooxml",
            "application/zip");

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "document-text-extractor");
        thread.setDaemon(true);
        return thread;
    });
    private static final Semaphore CONCURRENCY = new Semaphore(MAX_CONCURRENT_EXTRACTIONS);

    private final Tika tika = new Tika();
    private final AutoDetectParser parser = new AutoDetectParser();
    private final ExtractionLimits limits;

    public DocumentTextExtractorService() {
        this(ExtractionLimits.defaults());
    }

    public DocumentTextExtractorService(ExtractionLimits limits) {
        this.limits = limits;
    }

    @Autowired
    public DocumentTextExtractorService(
            @Value("${app.extraction.max-chars:" + ExtractionLimits.DEFAULT_MAX_CHARS + "}") int maxChars,
            @Value("${app.extraction.max-pdf-pages:" + ExtractionLimits.DEFAULT_MAX_PDF_PAGES + "}") int maxPdfPages,
            @Value("${app.extraction.max-docx-uncompressed-mb:100}") long maxDocxUncompressedMb,
            @Value("${app.extraction.max-docx-entries:" + ExtractionLimits.DEFAULT_MAX_DOCX_ENTRIES + "}") int maxDocxEntries,
            @Value("${app.extraction.max-compression-ratio:" + ExtractionLimits.DEFAULT_MAX_COMPRESSION_RATIO + "}") int maxRatio,
            @Value("${app.extraction.timeout-ms:" + ExtractionLimits.DEFAULT_TIMEOUT_MILLIS + "}") long timeoutMillis,
            @Value("${app.extraction.ocr.enabled:false}") boolean ocrEnabled,
            @Value("${app.extraction.ocr.language:vie+eng}") String ocrLanguage) {
        this(new ExtractionLimits(maxChars, maxPdfPages, maxDocxUncompressedMb * 1024 * 1024,
                maxDocxEntries, maxRatio, timeoutMillis, ocrEnabled, ocrLanguage));
    }

    public ExtractionLimits getLimits() {
        return limits;
    }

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
        String lowerName = fileName.toLowerCase(Locale.ROOT);
        String lowerMime = detectedMimeType.toLowerCase(Locale.ROOT);
        if (lowerName.endsWith(".pdf")) {
            return ALLOWED_PDF_MIME_TYPES.contains(lowerMime);
        }
        if (lowerName.endsWith(".docx")) {
            return ALLOWED_DOCX_MIME_TYPES.contains(lowerMime);
        }
        return false;
    }

    /**
     * Chỉ lấy phần văn bản (giữ tương thích với mã cũ). Nên dùng {@link #extract(Path)} để biết trạng thái.
     */
    public String extractText(Path filePath) {
        return extract(filePath).text();
    }

    /**
     * Trích xuất văn bản từ tệp đã lưu trên đĩa, áp dụng đầy đủ các giới hạn an toàn.
     */
    public ExtractionResult extract(Path filePath) {
        if (filePath == null || !Files.isRegularFile(filePath)) {
            return ExtractionResult.failed("Không tìm thấy tệp trên máy chủ");
        }
        boolean acquired = false;
        Future<ExtractionResult> future = null;
        try {
            acquired = CONCURRENCY.tryAcquire(limits.timeoutMillis(), TimeUnit.MILLISECONDS);
            if (!acquired) {
                return ExtractionResult.timeout(limits.timeoutMillis());
            }
            future = EXECUTOR.submit(() -> doExtract(filePath));
            return future.get(limits.timeoutMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            future.cancel(true);
            LOGGER.warn("Trích xuất quá thời gian {} ms: {}", limits.timeoutMillis(), filePath.getFileName());
            return ExtractionResult.timeout(limits.timeoutMillis());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return ExtractionResult.failed("Tác vụ trích xuất bị ngắt");
        } catch (ExecutionException exception) {
            LOGGER.warn("Lỗi không mong đợi khi trích xuất {}", filePath.getFileName(), exception.getCause());
            return ExtractionResult.failed("Lỗi không mong đợi khi trích xuất: " + exception.getCause());
        } finally {
            if (acquired) {
                CONCURRENCY.release();
            }
        }
    }

    private ExtractionResult doExtract(Path filePath) {
        String fileName = filePath.getFileName().toString();
        String lowerName = fileName.toLowerCase(Locale.ROOT);
        try {
            long fileSize = Files.size(filePath);
            if (fileSize == 0) {
                return ExtractionResult.rejected("Tệp rỗng");
            }

            ExtractionResult precheck = null;
            if (lowerName.endsWith(".pdf")) {
                precheck = precheckPdf(filePath);
            } else if (lowerName.endsWith(".docx")) {
                precheck = precheckDocx(filePath, fileSize);
            }
            if (precheck != null) {
                return precheck;
            }
            return parseWithTika(filePath, fileName, lowerName.endsWith(".pdf"));
        } catch (IOException exception) {
            LOGGER.warn("Không thể đọc tệp {}: {}", fileName, exception.getMessage());
            return ExtractionResult.failed("Không thể đọc tệp: " + exception.getMessage());
        }
    }

    /** Kiểm tra cấu trúc và số trang PDF trước khi parse toàn văn. Trả về null nếu hợp lệ. */
    private ExtractionResult precheckPdf(Path filePath) {
        try (PDDocument document = PDDocument.load(filePath.toFile(), MemoryUsageSetting.setupTempFileOnly())) {
            int pages = document.getNumberOfPages();
            if (pages > limits.maxPdfPages()) {
                return ExtractionResult.rejected(
                        "PDF có " + pages + " trang, vượt giới hạn " + limits.maxPdfPages() + " trang");
            }
            return null;
        } catch (InvalidPasswordException exception) {
            return ExtractionResult.failed("PDF được bảo vệ bằng mật khẩu");
        } catch (IOException exception) {
            return ExtractionResult.failed("PDF bị hỏng hoặc không đúng định dạng: " + exception.getMessage());
        }
    }

    /**
     * Giải nén thử DOCX theo luồng và đếm số byte thực tế (không tin kích thước khai báo trong ZIP header)
     * để phát hiện ZIP bomb trước khi đưa cho Tika/POI. Trả về null nếu hợp lệ.
     */
    private ExtractionResult precheckDocx(Path filePath, long compressedSize) throws IOException {
        long maxByRatio = compressedSize * (long) limits.maxCompressionRatio();
        long totalUncompressed = 0;
        int entries = 0;
        boolean hasMainPart = false;
        byte[] buffer = new byte[8192];

        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(filePath))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries++;
                if (entries > limits.maxDocxEntries()) {
                    return ExtractionResult.rejected("DOCX có quá nhiều thành phần (> " + limits.maxDocxEntries() + ")");
                }
                if (DOCX_MAIN_PART.equals(entry.getName())) {
                    hasMainPart = true;
                }
                int read;
                while ((read = zip.read(buffer)) != -1) {
                    totalUncompressed += read;
                    if (totalUncompressed > limits.maxDocxUncompressedBytes()) {
                        return ExtractionResult.rejected("DOCX giải nén vượt "
                                + (limits.maxDocxUncompressedBytes() / (1024 * 1024)) + " MB (nghi ZIP bomb)");
                    }
                    if (totalUncompressed > maxByRatio) {
                        return ExtractionResult.rejected("Tỉ lệ nén DOCX vượt "
                                + limits.maxCompressionRatio() + ":1 (nghi ZIP bomb)");
                    }
                }
            }
        } catch (ZipException exception) {
            return ExtractionResult.failed("DOCX bị hỏng: " + exception.getMessage());
        }

        if (entries == 0 || !hasMainPart) {
            return ExtractionResult.failed("DOCX không hợp lệ: thiếu " + DOCX_MAIN_PART);
        }
        return null;
    }

    private ExtractionResult parseWithTika(Path filePath, String fileName, boolean isPdf) throws IOException {
        BodyContentHandler handler = new BodyContentHandler(limits.maxChars());
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);
        boolean truncated = false;

        try (InputStream inputStream = Files.newInputStream(filePath)) {
            parser.parse(inputStream, handler, metadata, buildParseContext());
        } catch (SAXException | TikaException exception) {
            if (WriteLimitReachedException.isWriteLimitReached(exception)) {
                // Đạt giới hạn ký tự: giữ phần đã đọc thay vì bỏ toàn bộ nội dung.
                truncated = true;
            } else if (exception instanceof EncryptedDocumentException) {
                return ExtractionResult.failed("Tài liệu được mã hóa");
            } else {
                LOGGER.warn("Apache Tika không thể trích xuất {}: {}", fileName, exception.getMessage());
                return ExtractionResult.failed("Tệp bị hỏng hoặc không đọc được: " + exception.getMessage());
            }
        }

        String text = sanitizeExtractedText(handler.toString());
        if (text.length() > limits.maxChars()) {
            text = text.substring(0, limits.maxChars());
            truncated = true;
        }
        if (text.isEmpty()) {
            return ExtractionResult.noText(isPdf
                    ? (limits.ocrEnabled()
                            ? "Không nhận dạng được chữ kể cả khi đã OCR"
                            : "PDF không có lớp văn bản (có thể là bản scan) – cần bật OCR")
                    : "Tài liệu không có nội dung văn bản");
        }
        return truncated ? ExtractionResult.truncated(text, limits.maxChars()) : ExtractionResult.success(text);
    }

    private ParseContext buildParseContext() {
        ParseContext context = new ParseContext();
        PDFParserConfig pdfConfig = new PDFParserConfig();
        TesseractOCRConfig ocrConfig = new TesseractOCRConfig();
        if (limits.ocrEnabled()) {
            // AUTO: chỉ OCR những trang không có lớp văn bản (PDF scan); cần cài tesseract + gói ngôn ngữ "vie".
            pdfConfig.setOcrStrategy(PDFParserConfig.OCR_STRATEGY.AUTO);
            ocrConfig.setLanguage(limits.ocrLanguage());
        } else {
            pdfConfig.setOcrStrategy(PDFParserConfig.OCR_STRATEGY.NO_OCR);
            ocrConfig.setSkipOcr(true);
        }
        pdfConfig.setExtractInlineImages(false);
        // Giảm thiểu CVE-2025-54988 / CVE-2025-66516 (XXE qua XFA nhúng trong PDF, Tika 1.13–3.2.1):
        // không phân tích AcroForm/XFA. Văn bản thường của PDF vẫn được trích xuất đầy đủ.
        // Khắc phục triệt để: nâng Apache Tika lên 3.2.2 trở lên.
        pdfConfig.setExtractAcroFormContent(false);
        pdfConfig.setIfXFAExtractOnlyXFA(false);
        context.set(PDFParserConfig.class, pdfConfig);
        context.set(TesseractOCRConfig.class, ocrConfig);
        return context;
    }

    private String sanitizeExtractedText(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return "";
        }
        return rawText.replaceAll("\\s+", " ").trim();
    }
}
