package vn.edu.epu.quanlyhoso.attachment.service;

/**
 * Giới hạn tài nguyên khi trích xuất văn bản, chống tài liệu độc hại (ZIP bomb, PDF hàng nghìn trang...).
 *
 * @param maxChars                  số ký tự tối đa lưu vào CSDL / lập chỉ mục
 * @param maxPdfPages               số trang PDF tối đa
 * @param maxDocxUncompressedBytes  tổng dung lượng giải nén tối đa của DOCX
 * @param maxDocxEntries            số mục tối đa trong gói DOCX
 * @param maxCompressionRatio       tỉ lệ giải nén / nén tối đa của DOCX
 * @param timeoutMillis             thời gian xử lý tối đa cho một tệp
 * @param ocrEnabled                bật OCR Tesseract cho PDF scan (cần cài tesseract trên máy chủ)
 * @param ocrLanguage               ngôn ngữ OCR, ví dụ "vie+eng"
 */
public record ExtractionLimits(
        int maxChars,
        int maxPdfPages,
        long maxDocxUncompressedBytes,
        int maxDocxEntries,
        int maxCompressionRatio,
        long timeoutMillis,
        boolean ocrEnabled,
        String ocrLanguage) {

    public static final int DEFAULT_MAX_CHARS = 100_000;
    public static final int DEFAULT_MAX_PDF_PAGES = 500;
    public static final long DEFAULT_MAX_DOCX_UNCOMPRESSED_BYTES = 100L * 1024 * 1024;
    public static final int DEFAULT_MAX_DOCX_ENTRIES = 5_000;
    public static final int DEFAULT_MAX_COMPRESSION_RATIO = 100;
    public static final long DEFAULT_TIMEOUT_MILLIS = 30_000;

    public static ExtractionLimits defaults() {
        return new ExtractionLimits(
                DEFAULT_MAX_CHARS,
                DEFAULT_MAX_PDF_PAGES,
                DEFAULT_MAX_DOCX_UNCOMPRESSED_BYTES,
                DEFAULT_MAX_DOCX_ENTRIES,
                DEFAULT_MAX_COMPRESSION_RATIO,
                DEFAULT_TIMEOUT_MILLIS,
                false,
                "vie+eng");
    }
}
