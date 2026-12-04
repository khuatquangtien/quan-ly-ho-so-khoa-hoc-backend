package vn.edu.epu.quanlyhoso.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import org.apache.lucene.document.Document;
import org.junit.jupiter.api.Test;

import vn.edu.epu.quanlyhoso.project.entity.Project;
import vn.edu.epu.quanlyhoso.project.enums.ProjectStatus;
import vn.edu.epu.quanlyhoso.search.util.ProjectLuceneDocumentMapper;
import vn.edu.epu.quanlyhoso.search.util.ProjectLuceneFieldNames;

/**
 * Kiểm thử đơn vị cho ProjectLuceneDocumentMapper.
 */
public class ProjectLuceneDocumentMapperTest {

    private final ProjectLuceneDocumentMapper mapper = new ProjectLuceneDocumentMapper();

    @Test
    public void shouldMapProjectAndAttachmentContentToLuceneDocument() {
        Project project = new Project();
        project.setId(42);
        project.setTitle("Ứng dụng học máy dự báo phụ tải điện");
        project.setObjective("Tối ưu vận hành lưới điện");
        project.setExpectedProduct("Mô hình dự báo và báo cáo khoa học");
        project.setFaculty("Hệ thống điện");
        project.setStatus(ProjectStatus.ONGOING);
        project.setEstimatedBudget(new BigDecimal("150000000.50"));
        project.setApprovedBudget(new BigDecimal("120000000.00"));

        Document doc = mapper.toDocument(project, "Nội dung trích xuất từ tệp thuyết minh PDF");

        assertEquals("42", doc.get(ProjectLuceneFieldNames.ID));
        assertEquals("ung dung hoc may du bao phu tai dien", doc.get(ProjectLuceneFieldNames.TITLE_NORMALIZED));
        assertEquals("toi uu van hanh luoi dien", doc.get(ProjectLuceneFieldNames.OBJECTIVE_NORMALIZED));
        assertEquals("mo hinh du bao va bao cao khoa hoc", doc.get(ProjectLuceneFieldNames.EXPECTED_PRODUCT_NORMALIZED));
        assertNotNull(doc.getField(ProjectLuceneFieldNames.ATTACHMENT_CONTENT));
        assertNotNull(doc.getField(ProjectLuceneFieldNames.ATTACHMENT_CONTENT_NORMALIZED));
        assertNotNull(doc.getField(ProjectLuceneFieldNames.ESTIMATED_BUDGET));
        assertNotNull(doc.getField(ProjectLuceneFieldNames.APPROVED_BUDGET));
    }

    @Test
    public void shouldConvertBudgetBigDecimalToScaledLong() {
        assertEquals(15000000050L, mapper.toBudgetLong(new BigDecimal("150000000.50")));
        assertEquals(0L, mapper.toBudgetLong(BigDecimal.ZERO));
        assertNull(mapper.toBudgetLong(null));
    }

    @Test
    public void shouldHandleNullOptionalFieldsGracefully() {
        Project project = new Project();
        project.setId(7);
        project.setTitle("Đề tài tối giản");

        Document doc = mapper.toDocument(project);

        assertEquals("7", doc.get(ProjectLuceneFieldNames.ID));
        assertEquals("de tai toi gian", doc.get(ProjectLuceneFieldNames.TITLE_NORMALIZED));
        assertEquals("", doc.get(ProjectLuceneFieldNames.OBJECTIVE_NORMALIZED));
        assertNull(doc.getField(ProjectLuceneFieldNames.ESTIMATED_BUDGET));
    }
}
