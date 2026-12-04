package vn.edu.epu.quanlyhoso.project.service;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import vn.edu.epu.quanlyhoso.auth.entity.Account;
import vn.edu.epu.quanlyhoso.common.exception.ProfileIncompleteException;
import vn.edu.epu.quanlyhoso.common.exception.ResourceNotFoundException;
import vn.edu.epu.quanlyhoso.common.security.CurrentUserService;
import vn.edu.epu.quanlyhoso.lecturer.entity.Lecturer;
import vn.edu.epu.quanlyhoso.lecturer.repository.LecturerRepository;
import vn.edu.epu.quanlyhoso.lecturer.service.CurrentLecturerService;
import vn.edu.epu.quanlyhoso.project.dto.request.SubmitProjectSubmissionRequest;
import vn.edu.epu.quanlyhoso.project.dto.response.ProjectSubmissionResponse;
import vn.edu.epu.quanlyhoso.project.entity.Project;
import vn.edu.epu.quanlyhoso.project.entity.ProjectSubmission;
import vn.edu.epu.quanlyhoso.project.enums.ProjectStatus;
import vn.edu.epu.quanlyhoso.project.exception.DuplicateSubmissionException;
import vn.edu.epu.quanlyhoso.project.exception.InvalidProjectStatusException;
import vn.edu.epu.quanlyhoso.project.mapper.ProjectSubmissionMapper;
import vn.edu.epu.quanlyhoso.project.repository.ProjectRepository;
import vn.edu.epu.quanlyhoso.project.repository.ProjectSubmissionRepository;
import vn.edu.epu.quanlyhoso.common.utils.TransactionCallbacks;
import vn.edu.epu.quanlyhoso.messaging.DomainEventPublisher;
import vn.edu.epu.quanlyhoso.messaging.event.SearchIndexEvent;

@Service
public class ProjectSubmissionServiceImpl implements ProjectSubmissionService {

    private final ProjectRepository projectRepository;
    private final ProjectSubmissionRepository projectSubmissionRepository;
    private final ProjectSubmissionMapper projectSubmissionMapper;
    private final DomainEventPublisher eventPublisher;
    private final CurrentUserService currentUserService;
    private final LecturerRepository lecturerRepository;
    private final ProjectAccessService projectAccessService;
    private final CurrentLecturerService currentLecturerService;

    public ProjectSubmissionServiceImpl(
            ProjectRepository projectRepository,
            ProjectSubmissionRepository projectSubmissionRepository,
            ProjectSubmissionMapper projectSubmissionMapper,
            DomainEventPublisher eventPublisher,
            CurrentUserService currentUserService,
            LecturerRepository lecturerRepository,
            ProjectAccessService projectAccessService,
            CurrentLecturerService currentLecturerService) {
        this.projectRepository = projectRepository;
        this.projectSubmissionRepository = projectSubmissionRepository;
        this.projectSubmissionMapper = projectSubmissionMapper;
        this.eventPublisher = eventPublisher;
        this.currentUserService = currentUserService;
        this.lecturerRepository = lecturerRepository;
        this.projectAccessService = projectAccessService;
        this.currentLecturerService = currentLecturerService;
    }

    @Override
    @Transactional
    public ProjectSubmissionResponse submitFinalSubmission(
            Integer projectId,
            SubmitProjectSubmissionRequest request) {
        Project project = findProjectById(projectId);
        if (project.getStatus() != ProjectStatus.ONGOING) {
            throw new InvalidProjectStatusException("Final submissions can only be submitted for ONGOING projects");
        }
        Lecturer currentLecturer = currentLecturerService.getCurrentLecturerOrThrow();
        if (!isProjectLeader(project, currentLecturer)) {
            throw new AccessDeniedException("Only the project leader can submit the final submission");
        }
        // A project has only one final acceptance submission; the table also enforces
        // this with a unique project_id.
        if (projectSubmissionRepository.existsByProjectId(projectId)) {
            throw new DuplicateSubmissionException("Final submission already exists for project id: " + projectId);
        }

        ProjectSubmission submission = new ProjectSubmission();
        submission.setProject(project);
        submission.setSummaryReport(request.getSummaryReport());
        ProjectSubmission savedSubmission = projectSubmissionRepository.save(submission);

        // Final acceptance is the only lecturer flow that completes an ONGOING project.
        project.setStatus(ProjectStatus.COMPLETED);
        project.setSubmission(savedSubmission);
        projectRepository.save(project);
        syncProjectIndex(project);

        return projectSubmissionMapper.toResponse(savedSubmission);
    }

    @Override
    @Transactional(readOnly = true)
    public ProjectSubmissionResponse getSubmissionByProject(Integer projectId) {
        Project project = findProjectById(projectId);
        projectAccessService.assertCanView(project);
        ProjectSubmission submission = projectSubmissionRepository.findByProjectId(projectId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Final submission not found for project id: " + projectId));
        return projectSubmissionMapper.toResponse(submission);
    }

    private Project findProjectById(Integer projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new ResourceNotFoundException("Project not found with id: " + projectId));
    }

    private boolean isProjectLeader(Project project, Lecturer lecturer) {
        return project.getLeader().getId().equals(lecturer.getId());
    }

    /**
     * Cập nhật chỉ mục (trạng thái COMPLETED) chỉ sau khi transaction commit:
     * rollback thì chỉ mục không bị lệch so với MySQL; việc lập chỉ mục do consumer đảm nhận.
     */
    private void syncProjectIndex(Project project) {
        Integer projectId = project.getId();
        TransactionCallbacks.afterCommit(() -> eventPublisher.publish(SearchIndexEvent.upsert(projectId)));
    }
}
