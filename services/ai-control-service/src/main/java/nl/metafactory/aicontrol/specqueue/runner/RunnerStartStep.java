package nl.metafactory.aicontrol.specqueue.runner;

import nl.metafactory.aicontrol.client.WorkflowStartInputDto;
import nl.metafactory.aicontrol.config.SpecQueueProperties;
import nl.metafactory.aicontrol.model.Project;
import nl.metafactory.aicontrol.model.SpecQueueFailureReason;
import nl.metafactory.aicontrol.repository.ProjectRepository;
import nl.metafactory.aicontrol.service.ProjectWorkflowRunService;
import nl.metafactory.aicontrol.service.ProjectWorkflowRunService.BoundStart;
import nl.metafactory.aicontrol.service.WorkflowPreflightService;
import nl.metafactory.aicontrol.service.WorkflowStartEnrichmentService;
import nl.metafactory.aicontrol.specqueue.domain.SpecQueueEventType;
import nl.metafactory.aicontrol.specqueue.domain.SpecQueueItem;
import nl.metafactory.aicontrol.specqueue.runner.EmbabelRunnerClient.StartResult;
import nl.metafactory.aicontrol.specqueue.runner.SpecQueueRunnerTransitions.StartClaim;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;

import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.util.Optional;

/**
 * Starts the next item exactly once. A start whose outcome is unknown is failed, never retried.
 * <p>
 * The run is made for the user who queued the item: on a project with a repository it gets the same git
 * workspace as a dashboard start (clone, run branch, ticket for that user), and the start carries a runner
 * token naming that user, so the agent service attributes the run to them and the commits name them.
 */
@Component
public class RunnerStartStep {

    private static final Logger log = LoggerFactory.getLogger(RunnerStartStep.class);

    private final SpecQueueRunnerTransitions transitions;
    private final RunnerBindingStep bindingStep;
    private final EmbabelRunnerClient client;
    private final WorkflowPreflightService preflightService;
    private final WorkflowStartEnrichmentService enrichmentService;
    private final ProjectRepository projects;
    private final ProjectWorkflowRunService projectRuns;
    private final SpecQueueProperties.Runner config;
    private final Clock clock;

    public RunnerStartStep(SpecQueueRunnerTransitions transitions, RunnerBindingStep bindingStep,
                           EmbabelRunnerClient client, WorkflowPreflightService preflightService,
                           WorkflowStartEnrichmentService enrichmentService, ProjectRepository projects,
                           ProjectWorkflowRunService projectRuns,
                           SpecQueueProperties properties, ObjectProvider<Clock> clock) {
        this.transitions = transitions;
        this.bindingStep = bindingStep;
        this.client = client;
        this.preflightService = preflightService;
        this.enrichmentService = enrichmentService;
        this.projects = projects;
        this.projectRuns = projectRuns;
        this.config = properties.getRunner();
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    public void startNextItem(java.util.UUID projectId) {
        var claimed = transitions.claimNextItem(projectId);
        if (claimed.isEmpty()) {
            return;
        }
        StartClaim claim = claimed.get();
        Project project = projects.findById(projectId)
                .orElseThrow(() -> new IllegalStateException("Project of a claimed item is missing"));

        var binding = bindingStep.validate(claim.workflowId(), project.getName());
        if (binding instanceof RunnerBindingStep.Binding.Invalid) {
            transitions.failStart(projectId, claim.itemId(), SpecQueueFailureReason.WORKFLOW_INVALID, SpecQueueEventType.FAILED);
            return;
        }
        if (binding instanceof RunnerBindingStep.Binding.Unavailable unavailable) {
            transitions.revertStart(projectId, claim.itemId(), RunnerPollErrorCodes.forEmbabel(unavailable.code()));
            return;
        }

        WorkflowStartInputDto input;
        try {
            if (!preflightService.validateBeforeWorkflowStart(projectId).passed()) {
                transitions.failStart(projectId, claim.itemId(), SpecQueueFailureReason.PREFLIGHT_FAILED, SpecQueueEventType.FAILED);
                return;
            }
            input = enrichmentService.enrich(new WorkflowStartInputDto(null, claim.specFile(), null,
                    projectId.toString(), null, null, null));
        } catch (WorkflowStartEnrichmentService.SpecUnavailableException e) {
            if (e.notFound()) {
                // Final: the agents would get only the spec's name and invent a spec. Nothing was sent.
                log.warn("spec-queue.spec-not-found projectId={} itemId={} specFile={}", projectId, claim.itemId(),
                        claim.specFile());
                transitions.failStart(projectId, claim.itemId(), SpecQueueFailureReason.PREFLIGHT_FAILED,
                        SpecQueueEventType.FAILED);
            } else {
                log.warn("spec-queue.spec-unreadable projectId={} itemId={} specFile={}", projectId, claim.itemId(),
                        claim.specFile());
                transitions.revertStart(projectId, claim.itemId(), RunnerPollErrorCodes.PREFLIGHT_UNAVAILABLE);
            }
            return;
        } catch (RuntimeException e) {
            // Nothing was sent, so a transient preflight or enrich error is retried on the next tick.
            log.warn("spec-queue.preflight-unavailable projectId={} itemId={} error={}", projectId, claim.itemId(), e.getClass().getSimpleName());
            transitions.revertStart(projectId, claim.itemId(), RunnerPollErrorCodes.PREFLIGHT_UNAVAILABLE);
            return;
        }

        // A run on a project works in a git workspace prepared for the user who queued the item. Nothing has
        // been sent yet when this fails, but a retry on every tick would prepare a new workspace each time, so
        // the item fails and the queue halts until a human retries or skips it.
        Optional<BoundStart> bound;
        try {
            bound = projectRuns.bindToProjectWorkspace(claim.workflowId(), claim.specFile(), input,
                    claim.createdBySub(), claim.createdByUsername());
        } catch (ResponseStatusException | IllegalArgumentException e) {
            String reason = e instanceof ResponseStatusException rse
                    ? rse.getStatusCode().value() + " " + rse.getReason() : e.getClass().getSimpleName();
            log.warn("spec-queue.workspace-failed projectId={} itemId={} workflowId={} onBehalfOf={} reason={}",
                    projectId, claim.itemId(), claim.workflowId(), claim.createdByUsername(), reason);
            transitions.failStart(projectId, claim.itemId(), SpecQueueFailureReason.PREFLIGHT_FAILED, SpecQueueEventType.FAILED);
            return;
        }

        log.info("spec-queue.start projectId={} itemId={} workflowId={} onBehalfOf={} branch={}", projectId,
                claim.itemId(), claim.workflowId(), claim.createdByUsername(),
                bound.map(b -> b.workspace().branch()).orElse(null));
        StartResult result = client.startWorkflow(claim.workflowId(), bound.map(BoundStart::input).orElse(input),
                onBehalfOf(claim));
        switch (result) {
            case StartResult.Started started -> {
                recordStarted(claim, started);
                bound.ifPresent(b -> projectRuns.runStarted(b, claim.workflowId(), started.runId()));
            }
            case StartResult.Rejected rejected -> {
                bound.ifPresent(b -> projectRuns.runNotStarted(b, rejected.reason()));
                transitions.failStart(projectId, claim.itemId(),
                        SpecQueueFailureReason.START_REJECTED, SpecQueueEventType.START_REJECTED);
            }
            case StartResult.NotSent notSent -> {
                bound.ifPresent(b -> projectRuns.runNotStarted(b, "start not sent: " + notSent.reason()));
                transitions.revertStart(projectId, claim.itemId(), RunnerPollErrorCodes.forNotSent(notSent.reason()));
            }
            case StartResult.Ambiguous ambiguous -> {
                bound.ifPresent(b -> projectRuns.runNotStarted(b, "start outcome unknown: " + ambiguous.reason()));
                transitions.failStart(projectId, claim.itemId(),
                        SpecQueueFailureReason.START_OUTCOME_UNKNOWN, SpecQueueEventType.FAILED);
            }
        }
    }

    /** The user who queued the item; null for a claim without one (the runner then starts as itself). */
    private static RunnerTokenIssuer.OnBehalfOf onBehalfOf(StartClaim claim) {
        return claim.createdBySub() == null || claim.createdBySub().isBlank() ? null
                : new RunnerTokenIssuer.OnBehalfOf(claim.createdBySub(), claim.createdByUsername());
    }

    private void recordStarted(StartClaim claim, StartResult.Started started) {
        log.info("spec-queue.started projectId={} itemId={} workflowId={} runId={} onBehalfOf={}", claim.projectId(),
                claim.itemId(), claim.workflowId(), started.runId(), claim.createdByUsername());
        boolean recorded;
        try {
            recorded = transitions.recordStarted(claim.projectId(), claim.itemId(), started.runId(),
                    started.status(), started.startedAt());
        } catch (PessimisticLockingFailureException | OptimisticLockingFailureException e) {
            recorded = false;
        }
        if (!recorded) {
            // The run exists but could not be bound to the item. The runner holds no stop privilege.
            log.warn("spec-queue.orphan-run projectId={} itemId={} runId={} onBehalfOf={}", claim.projectId(), claim.itemId(),
                    started.runId(), claim.createdByUsername());
            transitions.recordOrphanRun(claim.projectId(), claim.itemId(), claim.workflowId(), started.runId());
        }
    }

    /** A start whose lease is still running belongs to a start in flight and is left alone. */
    public void expireStaleStart(SpecQueueItem item) {
        if (SpecQueueRunnerTransitions.isLeaseElapsed(item.getStartClaimedAt(), config.getStartLease(), clock.instant())) {
            transitions.expireStartIfLeaseElapsed(item.getProjectId(), item.getId());
        }
    }
}
