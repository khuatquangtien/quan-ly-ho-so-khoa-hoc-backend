package vn.edu.epu.quanlyhoso.project.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.AllArgsConstructor;
import vn.edu.epu.quanlyhoso.auth.entity.Account;
import vn.edu.epu.quanlyhoso.auth.repository.AccountRepository;
import vn.edu.epu.quanlyhoso.common.exception.BusinessException;
import vn.edu.epu.quanlyhoso.common.exception.ProfileIncompleteException;
import vn.edu.epu.quanlyhoso.common.exception.ResourceNotFoundException;
import vn.edu.epu.quanlyhoso.common.utils.TransactionCallbacks;
import vn.edu.epu.quanlyhoso.lecturer.entity.Lecturer;
import vn.edu.epu.quanlyhoso.lecturer.repository.LecturerRepository;
import vn.edu.epu.quanlyhoso.lecturer.service.CurrentLecturerService;
import vn.edu.epu.quanlyhoso.messaging.DomainEventPublisher;
import vn.edu.epu.quanlyhoso.messaging.event.NotificationEvent;
import vn.edu.epu.quanlyhoso.messaging.event.SearchIndexEvent;
import vn.edu.epu.quanlyhoso.project.dto.request.CreateProjectRequest;
import vn.edu.epu.quanlyhoso.project.dto.request.UpdateProjectBudgetRequest;
import vn.edu.epu.quanlyhoso.project.dto.request.UpdateProjectRequest;
import vn.edu.epu.quanlyhoso.project.dto.request.UpdateProjectStatusRequest;
import vn.edu.epu.quanlyhoso.project.dto.response.BudgetResponse;
import vn.edu.epu.quanlyhoso.project.dto.response.ProjectDetailResponse;
import vn.edu.epu.quanlyhoso.project.dto.response.ProjectResponse;
import vn.edu.epu.quanlyhoso.project.entity.Project;
import vn.edu.epu.quanlyhoso.project.entity.ProjectMember;
import vn.edu.epu.quanlyhoso.project.entity.ProjectMemberId;
import vn.edu.epu.quanlyhoso.project.enums.ProjectStatus;
import vn.edu.epu.quanlyhoso.project.exception.InvalidBudgetException;
import vn.edu.epu.quanlyhoso.project.exception.InvalidProjectStatusException;
import vn.edu.epu.quanlyhoso.project.mapper.BudgetMapper;
import vn.edu.epu.quanlyhoso.project.mapper.ProjectMapper;
import vn.edu.epu.quanlyhoso.project.repository.ProjectMemberRepository;
import vn.edu.epu.quanlyhoso.project.repository.ProjectRepository;
import vn.edu.epu.quanlyhoso.search.ProjectSearchIndexService;
import vn.edu.epu.quanlyhoso.search.dto.ProjectSearchCriteria;

@Service
@AllArgsConstructor
public class ProjectServiceImpl implements ProjectService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectServiceImpl.class);

    private final ProjectRepository projectRepository;
    private final AccountRepository accountRepository;
    private final LecturerRepository lecturerRepository;
    private final ProjectMemberRepository projectMemberRepository;
    private final ProjectMapper projectMapper;
    private final BudgetMapper budgetMapper;
    private final ProjectSearchIndexService projectSearchIndexService;
    private final ProjectAccessService projectAccessService;
    private final CurrentLecturerService currentLecturerService;
    private final DomainEventPublisher eventPublisher;

    @Override
    @Transactional
    public ProjectDetailResponse createProject(CreateProjectRequest request) {
        Lecturer leader = currentLecturerService.getCurrentLecturerOrThrow();
        validateEstimatedBudget(request.getEstimatedBudget());

        Project project = new Project();
        project.setTitle(request.getTitle());
        project.setObjective(request.getObjective());
        project.setExpectedProduct(request.getExpectedProduct());
        project.setEstimatedBudget(request.getEstimatedBudget());
        project.setFaculty(request.getFaculty());
        project.setLeader(leader);
        project.setStatus(ProjectStatus.PENDING);

        Project savedProject = projectRepository.save(project);
        List<ProjectMember> members = createProjectMembers(savedProject, request.getMemberIds(), leader.getId());
        if (!members.isEmpty()) {
            projectMemberRepository.saveAll(members);
            savedProject.setMembers(members);
        }

        syncProjectIndex(savedProject);
        return projectMapper.toDetailResponse(savedProject);
    }

    @Override
    @Transactional
    public ProjectDetailResponse updateProject(Integer projectId, UpdateProjectRequest request) {
        Project project = findProjectById(projectId);
        Account currentAccount = findCurrentAccount();
        boolean isAdmin = currentAccount.getRole() != null && "ADMIN".equals(currentAccount.getRole().getRoleName());
        if (!isAdmin) {
            Lecturer lecturer = currentLecturerService.getCurrentLecturerOrThrow();
            if (!project.getLeader().getId().equals(lecturer.getId())) {
                throw new AccessDeniedException("Chỉ chủ nhiệm đề tài mới có quyền chỉnh sửa");
            }
        }
        if (project.getStatus() != ProjectStatus.PENDING) {
            throw new BusinessException("Chỉ có thể chỉnh sửa đề tài khi đang ở trạng thái chờ duyệt (PENDING)");
        }
        validateEstimatedBudget(request.getEstimatedBudget());

        project.setTitle(request.getTitle());
        project.setObjective(request.getObjective());
        project.setExpectedProduct(request.getExpectedProduct());
        project.setEstimatedBudget(request.getEstimatedBudget());
        project.setFaculty(request.getFaculty());

        if (project.getMembers() != null && !project.getMembers().isEmpty()) {
            projectMemberRepository.deleteAll(project.getMembers());
            project.getMembers().clear();
        }
        List<ProjectMember> members = createProjectMembers(project, request.getMemberIds(),
                project.getLeader().getId());
        if (!members.isEmpty()) {
            projectMemberRepository.saveAll(members);
            project.setMembers(members);
        }

        Project updated = projectRepository.save(project);
        syncProjectIndex(updated);
        return projectMapper.toDetailResponse(updated);
    }

    @Override
    @Transactional
    public void deleteProject(Integer projectId) {
        Project project = findProjectById(projectId);
        Account currentAccount = findCurrentAccount();
        boolean isAdmin = currentAccount.getRole() != null && "ADMIN".equals(currentAccount.getRole().getRoleName());
        if (!isAdmin) {
            Lecturer lecturer = currentLecturerService.getCurrentLecturerOrThrow();
            if (!project.getLeader().getId().equals(lecturer.getId())) {
                throw new AccessDeniedException("Chỉ chủ nhiệm đề tài mới có quyền xóa");
            }
        }
        if (project.getStatus() != ProjectStatus.PENDING) {
            throw new BusinessException("Chỉ có thể xóa đề tài khi đang ở trạng thái chờ duyệt (PENDING)");
        }
        if (project.getMembers() != null && !project.getMembers().isEmpty()) {
            projectMemberRepository.deleteAll(project.getMembers());
        }
        projectRepository.delete(project);
        // Chỉ gỡ khỏi chỉ mục khi việc xóa trong MySQL đã commit thành công.
        TransactionCallbacks.afterCommit(() -> eventPublisher.publish(SearchIndexEvent.delete(projectId)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProjectResponse> searchProjects(
            ProjectStatus status,
            String faculty,
            String keyword,
            BigDecimal minEstimatedBudget,
            BigDecimal maxEstimatedBudget,
            BigDecimal minApprovedBudget,
            BigDecimal maxApprovedBudget) {
        validateBudgetRange(minEstimatedBudget, maxEstimatedBudget, "estimated budget");
        validateBudgetRange(minApprovedBudget, maxApprovedBudget, "approved budget");

        ProjectSearchCriteria criteria = buildSearchCriteria(
                status,
                faculty,
                keyword,
                minEstimatedBudget,
                maxEstimatedBudget,
                minApprovedBudget,
                maxApprovedBudget);

        if (hasLuceneCriteria(criteria)) {
            try {
                List<Integer> projectIds = projectSearchIndexService.searchProjectIds(criteria);
                List<Project> luceneProjects = loadProjectsByIdsPreservingOrder(projectIds);
                return projectMapper.toResponseList(filterNonLuceneFilters(luceneProjects, criteria));
            } catch (RuntimeException exception) {
                LOGGER.warn("Lucene project search failed. Falling back to MySQL filtering.", exception);
            }
        }

        return projectMapper.toResponseList(fallbackSearchProjects(criteria));
    }

    @Override
    @Transactional(readOnly = true)
    public ProjectDetailResponse getProjectById(Integer projectId) {
        Project project = findProjectById(projectId);
        projectAccessService.assertCanView(project);
        return projectMapper.toDetailResponse(project);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProjectResponse> getMyProjects() {
        Lecturer lecturer = currentLecturerService.getCurrentLecturerOrThrow();
        Map<Integer, Project> unique = new java.util.LinkedHashMap<>();
        projectRepository.findByLeaderId(lecturer.getId()).forEach(p -> unique.put(p.getId(), p));
        projectMemberRepository.findByLecturer_Id(lecturer.getId())
                .forEach(m -> unique.put(m.getProject().getId(), m.getProject()));
        return projectMapper.toResponseList(new ArrayList<>(unique.values()));
    }

    @Override
    @Transactional
    public ProjectDetailResponse updateProjectStatus(Integer projectId, UpdateProjectStatusRequest request) {
        Project project = findProjectById(projectId);
        ProjectStatus targetStatus = request.getStatus();
        validateAdminStatusTransition(project.getStatus(), targetStatus);
        project.setStatus(targetStatus);
        if (targetStatus == ProjectStatus.REJECTED) {
            project.setRejectionReason(request.getReason());
        } else {
            project.setRejectionReason(null);
        }
        Project updatedProject = projectRepository.save(project);
        syncProjectIndex(updatedProject);
        notifyLeader(updatedProject, "PROJECT_STATUS_CHANGED",
                "Đề tài chuyển sang trạng thái " + statusLabel(targetStatus),
                "Đề tài \"" + updatedProject.getTitle() + "\" đã được chuyển sang trạng thái "
                        + statusLabel(targetStatus)
                        + (targetStatus == ProjectStatus.REJECTED && request.getReason() != null
                                ? ". Lý do: " + request.getReason() : "."));
        return projectMapper.toDetailResponse(updatedProject);
    }

    @Override
    @Transactional
    public BudgetResponse updateApprovedBudget(Integer projectId, UpdateProjectBudgetRequest request) {
        Project project = findProjectById(projectId);
        BigDecimal approvedBudget = request.getApprovedBudget();
        if (approvedBudget == null || approvedBudget.compareTo(BigDecimal.ZERO) < 0) {
            throw new InvalidBudgetException("Approved budget must not be negative");
        }
        project.setApprovedBudget(approvedBudget);
        Project updatedProject = projectRepository.save(project);
        syncProjectIndex(updatedProject);
        notifyLeader(updatedProject, "PROJECT_BUDGET_APPROVED",
                "Kinh phí đề tài đã được phê duyệt",
                "Đề tài \"" + updatedProject.getTitle() + "\" được phê duyệt kinh phí "
                        + approvedBudget.toPlainString() + " VNĐ.");
        return budgetMapper.toResponse(updatedProject);
    }

    @Override
    @Transactional(readOnly = true)
    public BudgetResponse getProjectBudget(Integer projectId) {
        return budgetMapper.toResponse(findProjectById(projectId));
    }

    private List<Project> findProjectsByStatusAndFaculty(ProjectStatus status, String faculty) {
        boolean hasStatus = status != null;
        boolean hasFaculty = faculty != null && !faculty.isBlank();
        if (hasStatus && hasFaculty) {
            return projectRepository.findByStatusAndFaculty(status, faculty);
        }
        if (hasStatus) {
            return projectRepository.findByStatus(status);
        }
        if (hasFaculty) {
            return projectRepository.findByFaculty(faculty);
        }
        return projectRepository.findAll();
    }

    private ProjectSearchCriteria buildSearchCriteria(
            ProjectStatus status,
            String faculty,
            String keyword,
            BigDecimal minEstimatedBudget,
            BigDecimal maxEstimatedBudget,
            BigDecimal minApprovedBudget,
            BigDecimal maxApprovedBudget) {
        ProjectSearchCriteria criteria = new ProjectSearchCriteria();
        criteria.setStatus(status);
        criteria.setFaculty(faculty);
        criteria.setKeyword(keyword);
        criteria.setMinEstimatedBudget(minEstimatedBudget);
        criteria.setMaxEstimatedBudget(maxEstimatedBudget);
        criteria.setMinApprovedBudget(minApprovedBudget);
        criteria.setMaxApprovedBudget(maxApprovedBudget);
        return criteria;
    }

    private boolean hasLuceneCriteria(ProjectSearchCriteria criteria) {
        return normalizeKeyword(criteria.getKeyword()) != null
                || criteria.getMinEstimatedBudget() != null
                || criteria.getMaxEstimatedBudget() != null
                || criteria.getMinApprovedBudget() != null
                || criteria.getMaxApprovedBudget() != null;
    }

    private List<Project> loadProjectsByIdsPreservingOrder(List<Integer> projectIds) {
        if (projectIds.isEmpty()) {
            return List.of();
        }
        Map<Integer, Project> projectsById = projectRepository.findAllById(projectIds).stream()
                .collect(Collectors.toMap(Project::getId, Function.identity()));
        return projectIds.stream()
                .map(projectsById::get)
                .filter(project -> project != null)
                .toList();
    }

    private List<Project> fallbackSearchProjects(ProjectSearchCriteria criteria) {
        return filterProjects(
                findProjectsByStatusAndFaculty(criteria.getStatus(), criteria.getFaculty()),
                criteria);
    }

    private List<Project> filterNonLuceneFilters(List<Project> projects, ProjectSearchCriteria criteria) {
        String normalizedFaculty = normalizeKeyword(criteria.getFaculty());
        return projects.stream()
                .filter(project -> criteria.getStatus() == null || project.getStatus() == criteria.getStatus())
                .filter(project -> normalizedFaculty == null
                        || normalizedFaculty.equals(normalizeKeyword(project.getFaculty())))
                .toList();
    }

    private List<Project> filterProjects(List<Project> projects, ProjectSearchCriteria criteria) {
        String normalizedKeyword = normalizeKeyword(criteria.getKeyword());
        String normalizedFaculty = normalizeKeyword(criteria.getFaculty());
        return projects.stream()
                .filter(project -> criteria.getStatus() == null || project.getStatus() == criteria.getStatus())
                .filter(project -> normalizedFaculty == null
                        || normalizedFaculty.equals(normalizeKeyword(project.getFaculty())))
                .filter(project -> normalizedKeyword == null || containsKeyword(project, normalizedKeyword))
                .filter(project -> isWithinRange(
                        project.getEstimatedBudget(),
                        criteria.getMinEstimatedBudget(),
                        criteria.getMaxEstimatedBudget()))
                .filter(project -> isWithinRange(
                        project.getApprovedBudget(),
                        criteria.getMinApprovedBudget(),
                        criteria.getMaxApprovedBudget()))
                .toList();
    }

    private boolean containsKeyword(Project project, String normalizedKeyword) {
        return containsKeyword(project.getTitle(), normalizedKeyword)
                || containsKeyword(project.getObjective(), normalizedKeyword)
                || containsKeyword(project.getExpectedProduct(), normalizedKeyword);
    }

    private boolean containsKeyword(String value, String normalizedKeyword) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(normalizedKeyword);
    }

    private boolean isWithinRange(BigDecimal value, BigDecimal minValue, BigDecimal maxValue) {
        if (minValue == null && maxValue == null) {
            return true;
        }
        if (value == null) {
            return false;
        }
        if (minValue != null && value.compareTo(minValue) < 0) {
            return false;
        }
        return maxValue == null || value.compareTo(maxValue) <= 0;
    }

    private void validateBudgetRange(BigDecimal minValue, BigDecimal maxValue, String fieldName) {
        if (minValue != null && minValue.compareTo(BigDecimal.ZERO) < 0) {
            throw new InvalidBudgetException("Minimum " + fieldName + " must not be negative");
        }
        if (maxValue != null && maxValue.compareTo(BigDecimal.ZERO) < 0) {
            throw new InvalidBudgetException("Maximum " + fieldName + " must not be negative");
        }
        if (minValue != null && maxValue != null && minValue.compareTo(maxValue) > 0) {
            throw new InvalidBudgetException("Minimum " + fieldName + " must not be greater than maximum");
        }
    }

    /**
     * Phát sự kiện cập nhật chỉ mục sau khi transaction commit. Với RabbitMQ, việc lập chỉ mục chạy
     * bất đồng bộ ở consumer nên request không phải chờ Lucene; rollback thì không phát gì.
     */
    private void syncProjectIndex(Project project) {
        Integer projectId = project.getId();
        TransactionCallbacks.afterCommit(() -> eventPublisher.publish(SearchIndexEvent.upsert(projectId)));
    }

    private void notifyLeader(Project project, String type, String title, String message) {
        if (project.getLeader() == null || project.getLeader().getId() == null) {
            return;
        }
        NotificationEvent event = new NotificationEvent(
                project.getLeader().getId(), type, title, message, project.getId());
        TransactionCallbacks.afterCommit(() -> eventPublisher.publish(event));
    }

    private static String statusLabel(ProjectStatus status) {
        return switch (status) {
            case PENDING -> "Chờ duyệt";
            case ONGOING -> "Đang thực hiện";
            case COMPLETED -> "Đã hoàn thành";
            case REJECTED -> "Bị từ chối";
        };
    }

    private List<ProjectMember> createProjectMembers(Project project, List<Integer> memberIds, Integer leaderId) {
        if (memberIds == null || memberIds.isEmpty()) {
            return List.of();
        }

        Set<Integer> uniqueMemberIds = new HashSet<>();
        List<ProjectMember> members = new ArrayList<>();
        for (Integer memberId : memberIds) {
            if (memberId == null) {
                throw new BusinessException("Project member id must not be null");
            }
            if (!uniqueMemberIds.add(memberId)) {
                throw new BusinessException("Duplicate project member id: " + memberId);
            }
            if (memberId.equals(leaderId)) {
                throw new BusinessException("Project leader must not be included in cooperating lecturer ids");
            }
            Lecturer lecturer = findLecturerById(memberId);
            ProjectMember member = new ProjectMember();
            member.setId(new ProjectMemberId(project.getId(), lecturer.getId()));
            member.setProject(project);
            member.setLecturer(lecturer);
            members.add(member);
        }
        return members;
    }

    private void validateAdminStatusTransition(ProjectStatus currentStatus, ProjectStatus targetStatus) {
        if (targetStatus != ProjectStatus.ONGOING && targetStatus != ProjectStatus.REJECTED) {
            throw new InvalidProjectStatusException("Admin status update only supports ONGOING or REJECTED");
        }
        if (currentStatus != ProjectStatus.PENDING) {
            throw new InvalidProjectStatusException("Only PENDING projects can be approved or rejected");
        }
    }

    private void validateEstimatedBudget(BigDecimal estimatedBudget) {
        if (estimatedBudget == null || estimatedBudget.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidBudgetException("Estimated budget must be greater than zero");
        }
    }

    private String normalizeKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        return keyword.toLowerCase(Locale.ROOT);
    }

    private Lecturer findLecturerById(Integer lecturerId) {
        return lecturerRepository.findById(lecturerId)
                .orElseThrow(() -> new ResourceNotFoundException("Lecturer not found with id: " + lecturerId));
    }

    private Account findCurrentAccount() {
        String username = SecurityContextHolder.getContext().getAuthentication().getName();
        return accountRepository.findByUsername(username)
                .orElseThrow(() -> new ResourceNotFoundException("Current account not found"));
    }

    private Project findProjectById(Integer projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new ResourceNotFoundException("Project not found with id: " + projectId));
    }
}
