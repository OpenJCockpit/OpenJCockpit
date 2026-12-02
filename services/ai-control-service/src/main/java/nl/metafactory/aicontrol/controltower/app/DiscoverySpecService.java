package nl.metafactory.aicontrol.controltower.app;

import nl.metafactory.aicontrol.controltower.domain.DependencyGraph;
import nl.metafactory.aicontrol.controltower.domain.DiscoverySpec;
import nl.metafactory.aicontrol.controltower.domain.SpecContent;
import nl.metafactory.aicontrol.controltower.persistence.DiscoverySpecRepository;
import nl.metafactory.aicontrol.model.DiscoveryGraphDto;
import nl.metafactory.aicontrol.model.DiscoverySpecDto;
import nl.metafactory.aicontrol.model.DiscoverySpecStatus;
import nl.metafactory.aicontrol.model.Project;
import nl.metafactory.aicontrol.service.GitWorkspaceException;
import nl.metafactory.aicontrol.service.ProjectSpecService;
import nl.metafactory.aicontrol.service.ProjectSpecService.NewSpecFolder;
import nl.metafactory.aicontrol.service.ProjectSpecService.PublishedSpecFolder;
import nl.metafactory.aicontrol.service.ProjectSpecService.SpecFolderFile;
import nl.metafactory.common.security.CurrentUser;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.BRANCH_EXISTS;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.GIT_AUTH_FAILED;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.GIT_PUBLICATION_FAILED;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.GIT_URL_MISSING;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.INVALID_DEPENDENCIES;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.PROJECT_INACTIVE;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.PROJECT_NOT_FOUND;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.SPEC_NOT_DRAFT;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.SPEC_NOT_FOUND;

/**
 * The project's discovery specs, their dependency graph, and approval: a policy-checked publication of a DRAFT
 * spec to its own branch {@code spec/NNN-<slug>} (spec, plan, tasks and review files plus an index line), ready
 * for a pull request into the base branch.
 */
@Service
public class DiscoverySpecService {

    private final DiscoverySpecRepository specs;
    private final DiscoveryProjects projects;
    private final DiscoveryPolicyGuard policies;
    private final ProjectSpecService projectSpecs;
    private final SpecQueueReconciler reconciler;
    private final Clock clock;

    public DiscoverySpecService(DiscoverySpecRepository specs, DiscoveryProjects projects,
                                DiscoveryPolicyGuard policies, ProjectSpecService projectSpecs,
                                SpecQueueReconciler reconciler, ObjectProvider<Clock> clock) {
        this.specs = specs;
        this.projects = projects;
        this.policies = policies;
        this.projectSpecs = projectSpecs;
        this.reconciler = reconciler;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    public List<DiscoverySpecDto> list(UUID projectId) {
        projects.require(projectId);
        reconciler.reconcile(projectId);
        return specs.findByProjectIdOrderByOrdinalAsc(projectId).stream()
                .map(ControlTowerDtoMapper::toDto).toList();
    }

    public DiscoveryGraphDto graph(UUID projectId) {
        return ControlTowerDtoMapper.toDto(currentGraph(projectId));
    }

    /** The project's dependency graph after following the spec queue. */
    DependencyGraph.Graph currentGraph(UUID projectId) {
        projects.require(projectId);
        reconciler.reconcile(projectId);
        return validGraph(specs.findByProjectIdOrderByOrdinalAsc(projectId));
    }

    private static DependencyGraph.Graph validGraph(List<DiscoverySpec> all) {
        try {
            return DependencyGraph.of(all.stream().map(DependencyGraph.Node::of).toList());
        } catch (IllegalArgumentException e) {
            throw new ControlTowerException(INVALID_DEPENDENCIES, e.getMessage(), e);
        }
    }

    public DiscoverySpecDto approve(UUID projectId, UUID specId) {
        Project project = projects.requireActive(projectId);
        DiscoverySpec spec = specs.findByIdAndProjectId(specId, projectId)
                .orElseThrow(() -> new ControlTowerException(SPEC_NOT_FOUND, "Spec not found"));
        if (spec.getStatus() != DiscoverySpecStatus.DRAFT) {
            throw new ControlTowerException(SPEC_NOT_DRAFT, "Only a DRAFT spec can be approved; this one is "
                    + spec.getStatus());
        }
        List<DiscoverySpec> all = specs.findByProjectIdOrderByOrdinalAsc(projectId);
        validGraph(all);
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("specId", spec.getId().toString());
        attributes.put("createdBy", spec.getCreatedBy());
        attributes.put("acceptanceCriteriaCount", SpecContent.acceptanceCriteriaCount(spec.getBody()));
        attributes.put("containsSecret", SpecContent.containsSecret(spec.getBody()));
        policies.check(DiscoveryPolicyGuard.APPROVE, projectId, project.getName(), null, attributes);

        String approver = CurrentUser.username();
        List<String> reserved = all.stream().map(DiscoverySpec::getSpecFile).filter(Objects::nonNull).toList();
        PublishedSpecFolder published;
        try {
            published = projectSpecs.publishNewSpecFolder(projectId, folder(spec), reserved, approver);
        } catch (GitWorkspaceException e) {
            throw new ControlTowerException(switch (e.getErrorCode()) {
                case NO_SELECTED_PROJECT, PROJECT_NOT_FOUND -> PROJECT_NOT_FOUND;
                case PROJECT_INACTIVE -> PROJECT_INACTIVE;
                case GIT_URL_MISSING -> GIT_URL_MISSING;
                case GIT_AUTH_FAILED -> GIT_AUTH_FAILED;
                case BRANCH_CREATE_FAILED -> BRANCH_EXISTS;
                default -> GIT_PUBLICATION_FAILED;
            }, e.getMessage(), e);
        }
        spec.approve(published.specFile(), published.branch(), published.commitHash(), published.pullRequestUrl(),
                approver, clock.instant());
        try {
            return ControlTowerDtoMapper.toDto(specs.saveAndFlush(spec));
        } catch (OptimisticLockingFailureException e) {
            throw new ControlTowerException(SPEC_NOT_DRAFT, "The spec was approved at the same time; branch "
                    + published.branch() + " may be left over", e);
        }
    }

    private static NewSpecFolder folder(DiscoverySpec spec) {
        String id = spec.getId().toString();
        return new NewSpecFolder(spec.getSlug(), spec.getTitle(), List.of(
                new SpecFolderFile("spec.md", spec.getBody(), "Add specification " + id + ": " + spec.getTitle()),
                new SpecFolderFile("plan.md", "# Plan\n\nTo be developed during implementation.\n",
                        "Add implementation plan for " + id),
                new SpecFolderFile("tasks.md", "# Tasks\n\n- [ ] Implement the acceptance criteria.\n",
                        "Add task list for " + id),
                new SpecFolderFile("review.md", "# Review\n\nPending implementation.\n",
                        "Add review checklist for " + id)));
    }
}
