package vn.edu.epu.quanlyhoso.attachment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;

import jakarta.persistence.EntityNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import vn.edu.epu.quanlyhoso.attachment.service.AttachmentAccessService;
import vn.edu.epu.quanlyhoso.auth.entity.Account;
import vn.edu.epu.quanlyhoso.auth.entity.Role;
import vn.edu.epu.quanlyhoso.common.security.CurrentUserService;
import vn.edu.epu.quanlyhoso.council.entity.CouncilAssignment;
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
 * Kiểm thử phân quyền theo chủ sở hữu tài nguyên cho tệp đính kèm.
 */
public class AttachmentAccessServiceTest {

    private static final long PROJECT_ID = 10L;
    private static final long PAPER_ID = 20L;
    private static final int LEADER_ID = 1;
    private static final int MEMBER_ID = 2;
    private static final int COUNCIL_MEMBER_ID = 3;
    private static final int STRANGER_ID = 4;
    private static final long COUNCIL_ID = 50L;

    private CurrentUserService currentUserService;
    private LecturerRepository lecturerRepository;
    private AttachmentAccessService accessService;

    @BeforeEach
    void setUp() {
        currentUserService = mock(CurrentUserService.class);
        lecturerRepository = mock(LecturerRepository.class);
        ProjectRepository projectRepository = mock(ProjectRepository.class);
        ProjectMemberRepository projectMemberRepository = mock(ProjectMemberRepository.class);
        PaperRepository paperRepository = mock(PaperRepository.class);
        CouncilAssignmentRepository councilAssignmentRepository = mock(CouncilAssignmentRepository.class);
        CouncilMemberRepository councilMemberRepository = mock(CouncilMemberRepository.class);

        Lecturer leader = new Lecturer();
        leader.setId(LEADER_ID);
        Project project = new Project();
        project.setId((int) PROJECT_ID);
        project.setLeader(leader);
        when(projectRepository.findById((int) PROJECT_ID)).thenReturn(Optional.of(project));
        when(projectRepository.findById(999)).thenReturn(Optional.empty());

        when(projectMemberRepository.existsByProject_IdAndLecturer_Id(anyInt(), anyInt()))
                .thenAnswer(inv -> inv.getArgument(1, Integer.class) == MEMBER_ID);

        CouncilAssignment assignment = new CouncilAssignment();
        assignment.setCouncilId(COUNCIL_ID);
        assignment.setProjectId(PROJECT_ID);
        when(councilAssignmentRepository.findByProjectId(PROJECT_ID)).thenReturn(Optional.of(assignment));
        when(councilMemberRepository.existsByCouncilIdAndLecturerId(anyLong(), anyLong()))
                .thenAnswer(inv -> inv.getArgument(0, Long.class) == COUNCIL_ID
                        && inv.getArgument(1, Long.class) == COUNCIL_MEMBER_ID);

        Paper paper = new Paper();
        paper.setId((int) PAPER_ID);
        paper.setCreatorId(LEADER_ID);
        when(paperRepository.findById((int) PAPER_ID)).thenReturn(Optional.of(paper));

        accessService = new AttachmentAccessService(currentUserService, lecturerRepository, projectRepository,
                projectMemberRepository, paperRepository, councilAssignmentRepository, councilMemberRepository);
    }

    @Test
    public void adminCanViewAndModifyAnything() {
        loginAs("ADMIN", null);
        assertDoesNotThrow(() -> accessService.checkCanView(PROJECT_ID, null));
        assertDoesNotThrow(() -> accessService.checkCanModify(PROJECT_ID, null));
        assertDoesNotThrow(() -> accessService.checkCanModify(null, PAPER_ID));
    }

    @Test
    public void projectLeaderCanViewAndModify() {
        loginAs("LECTURER", LEADER_ID);
        assertDoesNotThrow(() -> accessService.checkCanView(PROJECT_ID, null));
        assertDoesNotThrow(() -> accessService.checkCanModify(PROJECT_ID, null));
    }

    @Test
    public void projectMemberCanViewAndModify() {
        loginAs("LECTURER", MEMBER_ID);
        assertDoesNotThrow(() -> accessService.checkCanView(PROJECT_ID, null));
        assertDoesNotThrow(() -> accessService.checkCanModify(PROJECT_ID, null));
    }

    @Test
    public void assignedCouncilMemberCanViewButNotModify() {
        loginAs("LECTURER", COUNCIL_MEMBER_ID);
        assertDoesNotThrow(() -> accessService.checkCanView(PROJECT_ID, null));
        assertThrows(AccessDeniedException.class, () -> accessService.checkCanModify(PROJECT_ID, null));
    }

    @Test
    public void unrelatedLecturerIsDenied() {
        loginAs("LECTURER", STRANGER_ID);
        assertThrows(AccessDeniedException.class, () -> accessService.checkCanView(PROJECT_ID, null));
        assertThrows(AccessDeniedException.class, () -> accessService.checkCanModify(PROJECT_ID, null));
        assertThrows(AccessDeniedException.class, () -> accessService.checkCanView(null, PAPER_ID));
    }

    @Test
    public void paperCreatorCanAccessOwnPaperOnly() {
        loginAs("LECTURER", LEADER_ID);
        assertDoesNotThrow(() -> accessService.checkCanView(null, PAPER_ID));
        assertDoesNotThrow(() -> accessService.checkCanModify(null, PAPER_ID));

        loginAs("LECTURER", MEMBER_ID);
        assertThrows(AccessDeniedException.class, () -> accessService.checkCanModify(null, PAPER_ID));
    }

    @Test
    public void accountWithoutLecturerProfileIsDenied() {
        loginAs("LECTURER", null);
        assertThrows(AccessDeniedException.class, () -> accessService.checkCanView(PROJECT_ID, null));
    }

    @Test
    public void unknownProjectReturnsNotFound() {
        loginAs("LECTURER", LEADER_ID);
        assertThrows(EntityNotFoundException.class, () -> accessService.checkCanView(999L, null));
    }

    private void loginAs(String roleName, Integer lecturerId) {
        Role role = new Role();
        role.setRoleName(roleName);
        Account account = new Account();
        account.setId(lecturerId == null ? 100 : 100 + lecturerId);
        account.setRole(role);
        when(currentUserService.getCurrentAccount()).thenReturn(account);
        if (lecturerId == null) {
            when(lecturerRepository.findByAccountId(account.getId())).thenReturn(Optional.empty());
        } else {
            Lecturer lecturer = new Lecturer();
            lecturer.setId(lecturerId);
            when(lecturerRepository.findByAccountId(account.getId())).thenReturn(Optional.of(lecturer));
        }
    }
}
