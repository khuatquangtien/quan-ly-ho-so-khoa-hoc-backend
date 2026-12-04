package vn.edu.epu.quanlyhoso.attachment.service;

import java.util.Objects;

import jakarta.persistence.EntityNotFoundException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import vn.edu.epu.quanlyhoso.attachment.entity.Attachment;
import vn.edu.epu.quanlyhoso.auth.entity.Account;
import vn.edu.epu.quanlyhoso.common.security.CurrentUserService;
import vn.edu.epu.quanlyhoso.council.repository.CouncilAssignmentRepository;
import vn.edu.epu.quanlyhoso.council.repository.CouncilMemberRepository;
import vn.edu.epu.quanlyhoso.lecturer.entity.Lecturer;
import vn.edu.epu.quanlyhoso.lecturer.repository.LecturerRepository;
import vn.edu.epu.quanlyhoso.paper.entity.Paper;
import vn.edu.epu.quanlyhoso.paper.repository.PaperRepository;
import vn.edu.epu.quanlyhoso.project.entity.Project;
import vn.edu.epu.quanlyhoso.project.repository.ProjectMemberRepository;
import vn.edu.epu.quanlyhoso.project.repository.ProjectRepository;

/**
 * Kiểm tra quyền truy cập tệp đính kèm theo tài nguyên cụ thể (object-level authorization),
 * không chỉ dựa vào việc người dùng đã đăng nhập.
 *
 * <pre>
 *                         Xem/tải/liệt kê     Tải lên/xóa
 * ADMIN                         ✔                 ✔
 * Chủ nhiệm đề tài              ✔                 ✔
 * Thành viên đề tài             ✔                 ✔
 * Thành viên hội đồng được giao ✔                 ✘
 * Người tạo bài báo             ✔                 ✔
 * Người khác                    ✘                 ✘
 * </pre>
 */
@Service
public class AttachmentAccessService {

    private static final String ADMIN_ROLE = "ADMIN";

    private final CurrentUserService currentUserService;
    private final LecturerRepository lecturerRepository;
    private final ProjectRepository projectRepository;
    private final ProjectMemberRepository projectMemberRepository;
    private final PaperRepository paperRepository;
    private final CouncilAssignmentRepository councilAssignmentRepository;
    private final CouncilMemberRepository councilMemberRepository;

    public AttachmentAccessService(
            CurrentUserService currentUserService,
            LecturerRepository lecturerRepository,
            ProjectRepository projectRepository,
            ProjectMemberRepository projectMemberRepository,
            PaperRepository paperRepository,
            CouncilAssignmentRepository councilAssignmentRepository,
            CouncilMemberRepository councilMemberRepository) {
        this.currentUserService = currentUserService;
        this.lecturerRepository = lecturerRepository;
        this.projectRepository = projectRepository;
        this.projectMemberRepository = projectMemberRepository;
        this.paperRepository = paperRepository;
        this.councilAssignmentRepository = councilAssignmentRepository;
        this.councilMemberRepository = councilMemberRepository;
    }

    public void checkCanView(Attachment attachment) {
        checkCanView(attachment.getProjectId(), attachment.getPaperId());
    }

    public void checkCanModify(Attachment attachment) {
        checkCanModify(attachment.getProjectId(), attachment.getPaperId());
    }

    public void checkCanView(Long projectId, Long paperId) {
        check(projectId, paperId, true);
    }

    public void checkCanModify(Long projectId, Long paperId) {
        check(projectId, paperId, false);
    }

    private void check(Long projectId, Long paperId, boolean readOnly) {
        Account account = currentUserService.getCurrentAccount();
        if (isAdmin(account)) {
            return;
        }
        Lecturer lecturer = lecturerRepository.findByAccountId(account.getId())
                .orElseThrow(() -> new AccessDeniedException("Bạn không có quyền truy cập tệp đính kèm này"));
        Integer lecturerId = lecturer.getId();

        boolean allowed = false;
        if (projectId != null) {
            allowed = canAccessProject(projectId, lecturerId, readOnly);
        }
        if (!allowed && paperId != null) {
            allowed = canAccessPaper(paperId, lecturerId);
        }
        if (!allowed) {
            throw new AccessDeniedException(readOnly
                    ? "Bạn không có quyền xem tệp đính kèm này"
                    : "Bạn không có quyền thay đổi tệp đính kèm này");
        }
    }

    private boolean canAccessProject(Long projectId, Integer lecturerId, boolean readOnly) {
        Project project = projectRepository.findById(projectId.intValue())
                .orElseThrow(() -> new EntityNotFoundException("Project not found with id: " + projectId));
        if (project.getLeader() != null && Objects.equals(project.getLeader().getId(), lecturerId)) {
            return true;
        }
        if (projectMemberRepository.existsByProject_IdAndLecturer_Id(projectId.intValue(), lecturerId)) {
            return true;
        }
        // Thành viên hội đồng được giao đánh giá đề tài chỉ được xem, không được sửa/xóa minh chứng.
        return readOnly && councilAssignmentRepository.findByProjectId(projectId)
                .map(assignment -> councilMemberRepository.existsByCouncilIdAndLecturerId(
                        assignment.getCouncilId(), lecturerId.longValue()))
                .orElse(false);
    }

    private boolean canAccessPaper(Long paperId, Integer lecturerId) {
        Paper paper = paperRepository.findById(paperId.intValue())
                .orElseThrow(() -> new EntityNotFoundException("Paper not found with id: " + paperId));
        return paper.getCreatorId() == lecturerId;
    }

    private boolean isAdmin(Account account) {
        return account.getRole() != null && ADMIN_ROLE.equals(account.getRole().getRoleName());
    }
}
