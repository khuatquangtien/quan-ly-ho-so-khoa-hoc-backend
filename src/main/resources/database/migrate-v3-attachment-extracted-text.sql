-- Run once on an existing MySQL database before deploying the Apache Tika + Lucene attachment search version.
--
-- Chinh sach luu noi dung trich xuat:
--   * extracted_text chi luu toi da app.extraction.max-chars ky tu (mac dinh 100.000); noi dung dai hon bi cat
--     va danh dau extraction_status = 'TRUNCATED'.
--   * Noi dung gan voi ban ghi tep: xoa tep -> xoa luon noi dung; thay tep = xoa tep cu + tai tep moi
--     (tep moi duoc trich xuat lai tu dau).
--   * extraction_status cho biet ket qua: SUCCESS, TRUNCATED, NO_TEXT (PDF scan, can OCR),
--     FAILED, REJECTED, TIMEOUT, PENDING / NULL (du lieu cu chua trich xuat).
ALTER TABLE attachments ADD COLUMN extracted_text LONGTEXT NULL;
ALTER TABLE attachments ADD COLUMN extraction_status VARCHAR(20) NULL;
ALTER TABLE attachments ADD COLUMN extraction_message VARCHAR(500) NULL;
ALTER TABLE attachments ADD COLUMN extracted_at DATETIME NULL;

-- Du lieu cu: danh dau chua trich xuat. Sau khi deploy, ADMIN goi
--   POST /api/admin/projects/search-index/rebuild
-- de trich xuat, luu trang thai va lap chi muc lai toan bo (moi tep cu chi bi trich xuat mot lan).
UPDATE attachments SET extraction_status = 'PENDING' WHERE extraction_status IS NULL;
