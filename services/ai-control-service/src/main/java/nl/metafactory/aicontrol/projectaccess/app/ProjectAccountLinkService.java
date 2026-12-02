package nl.metafactory.aicontrol.projectaccess.app;

import nl.metafactory.aicontrol.model.ProjectAccountLinkDto;
import nl.metafactory.aicontrol.model.ProjectAccountLinkRequest;
import nl.metafactory.aicontrol.projectaccess.app.ProjectAccountLinkException.Code;
import nl.metafactory.aicontrol.projectaccess.domain.ProjectAccountLink;
import nl.metafactory.aicontrol.projectaccess.persistence.ProjectAccountLinkRepository;
import nl.metafactory.aicontrol.repository.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

/** Manages which IAM accounts are linked to a project. Only administrators reach these use cases. */
@Service
@Transactional
public class ProjectAccountLinkService {

    private static final Logger log = LoggerFactory.getLogger(ProjectAccountLinkService.class);

    private final ProjectAccountLinkRepository links;
    private final ProjectRepository projects;
    private final Clock clock;

    @Autowired
    public ProjectAccountLinkService(ProjectAccountLinkRepository links, ProjectRepository projects) {
        this(links, projects, Clock.systemUTC());
    }

    ProjectAccountLinkService(ProjectAccountLinkRepository links, ProjectRepository projects, Clock clock) {
        this.links = links;
        this.projects = projects;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<ProjectAccountLinkDto> list(UUID projectId) {
        requireProject(projectId);
        return links.findAllByProjectIdOrderByAssignedAtAsc(projectId).stream()
                .map(ProjectAccountLinkService::toDto)
                .toList();
    }

    public ProjectAccountLinkDto assign(UUID projectId, ProjectAccountLinkRequest request, String assignedBy) {
        requireProject(projectId);
        String accountId = request.accountId().strip();
        if (links.existsByProjectIdAndAccountId(projectId, accountId)) {
            throw alreadyLinked(accountId);
        }
        var link = ProjectAccountLink.assign(projectId, accountId, blankToNull(request.displayName()), assignedBy,
                clock.instant());
        try {
            links.saveAndFlush(link);
        } catch (DataIntegrityViolationException e) {
            throw alreadyLinked(accountId);
        }
        log.info("project-access.assigned projectId={} accountId={} by={}", projectId, accountId, assignedBy);
        return toDto(link);
    }

    public void revoke(UUID projectId, String accountId, String revokedBy) {
        requireProject(projectId);
        var link = links.findByProjectIdAndAccountId(projectId, accountId)
                .orElseThrow(() -> new ProjectAccountLinkException(Code.LINK_NOT_FOUND,
                        "Account " + accountId + " is not linked to this project"));
        links.delete(link);
        log.info("project-access.revoked projectId={} accountId={} by={}", projectId, accountId, revokedBy);
    }

    private void requireProject(UUID projectId) {
        if (!projects.existsById(projectId)) {
            throw new ProjectAccountLinkException(Code.PROJECT_NOT_FOUND, "Project not found: " + projectId);
        }
    }

    private static ProjectAccountLinkException alreadyLinked(String accountId) {
        return new ProjectAccountLinkException(Code.ACCOUNT_ALREADY_LINKED,
                "Account " + accountId + " is already linked to this project");
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static ProjectAccountLinkDto toDto(ProjectAccountLink link) {
        return new ProjectAccountLinkDto(link.getAccountId(), link.getDisplayName(), link.getAssignedBy(),
                link.getAssignedAt());
    }
}
