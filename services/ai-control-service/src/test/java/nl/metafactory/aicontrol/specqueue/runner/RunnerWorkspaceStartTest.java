package nl.metafactory.aicontrol.specqueue.runner;

import nl.metafactory.aicontrol.client.WorkflowStartInputDto;
import nl.metafactory.aicontrol.config.SpecQueueProperties;
import nl.metafactory.aicontrol.model.Project;
import nl.metafactory.aicontrol.model.SpecQueueFailureReason;
import nl.metafactory.aicontrol.model.WorkflowPreflightResult;
import nl.metafactory.aicontrol.repository.ProjectRepository;
import nl.metafactory.aicontrol.service.GitWorkspaceJobService.PreparedWorkspace;
import nl.metafactory.aicontrol.service.ProjectWorkflowRunService;
import nl.metafactory.aicontrol.service.ProjectWorkflowRunService.BoundStart;
import nl.metafactory.aicontrol.service.WorkflowPreflightService;
import nl.metafactory.aicontrol.service.WorkflowStartEnrichmentService;
import nl.metafactory.aicontrol.specqueue.domain.SpecQueueEventType;
import nl.metafactory.aicontrol.specqueue.runner.EmbabelRunnerClient.AmbiguousReason;
import nl.metafactory.aicontrol.specqueue.runner.EmbabelRunnerClient.NotSentReason;
import nl.metafactory.aicontrol.specqueue.runner.EmbabelRunnerClient.StartResult;
import nl.metafactory.aicontrol.specqueue.runner.SpecQueueRunnerTransitions.StartClaim;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A queued item runs like a dashboard start of the user who queued it: in a git workspace prepared for that
 * user, started with a runner token naming that user.
 */
class RunnerWorkspaceStartTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final RunnerTokenIssuer.OnBehalfOf TONY = new RunnerTokenIssuer.OnBehalfOf("sub-tony", "tony");

    private final UUID projectId = UUID.randomUUID();
    private final UUID itemId = UUID.randomUUID();
    private final SpecQueueRunnerTransitions transitions = mock(SpecQueueRunnerTransitions.class);
    private final RunnerBindingStep binding = mock(RunnerBindingStep.class);
    private final EmbabelRunnerClient client = mock(EmbabelRunnerClient.class);
    private final WorkflowPreflightService preflight = mock(WorkflowPreflightService.class);
    private final WorkflowStartEnrichmentService enrichment = mock(WorkflowStartEnrichmentService.class);
    private final ProjectRepository projects = mock(ProjectRepository.class);
    private final ProjectWorkflowRunService projectRuns = mock(ProjectWorkflowRunService.class);

    private final WorkflowStartInputDto enriched = new WorkflowStartInputDto(null, "# Spec", "https://github.com/o/r.git",
            null, null, null, "main");
    private final WorkflowStartInputDto withTicket = enriched.withGitWorkspaceTicket("ticket-1");
    private final BoundStart bound = new BoundStart(
            new PreparedWorkspace(UUID.randomUUID(), "ws-1", "https://github.com/o/r.git", "agentic/wf-1"), withTicket);
    private RunnerStartStep step;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ObjectProvider<Clock> clock = mock(ObjectProvider.class);
        when(clock.getIfAvailable(any())).thenReturn(Clock.fixed(NOW, ZoneOffset.UTC));
        var project = mock(Project.class);
        when(project.getName()).thenReturn("proj");
        when(projects.findById(projectId)).thenReturn(Optional.of(project));
        when(transitions.claimNextItem(projectId)).thenReturn(Optional.of(
                new StartClaim(projectId, itemId, "wf", "a.md", "sub-tony", "tony")));
        when(binding.validate("wf", "proj")).thenReturn(new RunnerBindingStep.Binding.Valid());
        when(preflight.validateBeforeWorkflowStart(projectId)).thenReturn(WorkflowPreflightResult.ok());
        when(enrichment.enrich(any())).thenReturn(enriched);
        step = new RunnerStartStep(transitions, binding, client, preflight, enrichment, projects, projectRuns,
                new SpecQueueProperties(), clock);
    }

    @Test
    void theWorkspaceIsPreparedForTheUserWhoQueuedTheItem() {
        when(projectRuns.bindToProjectWorkspace("wf", "a.md", enriched, "sub-tony", "tony")).thenReturn(Optional.of(bound));
        when(client.startWorkflow("wf", withTicket, TONY)).thenReturn(new StartResult.Started("run-1", "RUNNING", NOW));
        when(transitions.recordStarted(projectId, itemId, "run-1", "RUNNING", NOW)).thenReturn(true);

        step.startNextItem(projectId);

        verify(client).startWorkflow("wf", withTicket, TONY);
        verify(transitions).recordStarted(projectId, itemId, "run-1", "RUNNING", NOW);
        verify(projectRuns).runStarted(bound, "wf", "run-1");
        verify(projectRuns, never()).runNotStarted(any(), any());
    }

    @Test
    void anOrphanRunStillGetsItsFinalCommitAndPush() {
        when(projectRuns.bindToProjectWorkspace(any(), any(), any(), any(), any())).thenReturn(Optional.of(bound));
        when(client.startWorkflow("wf", withTicket, TONY)).thenReturn(new StartResult.Started("run-1", "RUNNING", NOW));
        when(transitions.recordStarted(projectId, itemId, "run-1", "RUNNING", NOW)).thenReturn(false);

        step.startNextItem(projectId);

        verify(transitions).recordOrphanRun(projectId, itemId, "wf", "run-1");
        verify(projectRuns).runStarted(bound, "wf", "run-1");
    }

    @Test
    void aProjectWithoutRepositoryStartsPlainOnBehalfOfTheUser() {
        when(projectRuns.bindToProjectWorkspace(any(), any(), any(), any(), any())).thenReturn(Optional.empty());
        when(client.startWorkflow("wf", enriched, TONY)).thenReturn(new StartResult.Started("run-1", "RUNNING", NOW));
        when(transitions.recordStarted(projectId, itemId, "run-1", "RUNNING", NOW)).thenReturn(true);

        step.startNextItem(projectId);

        verify(client).startWorkflow("wf", enriched, TONY);
        verify(projectRuns, never()).runStarted(any(), any(), any());
    }

    @Test
    void aWorkspaceThatCannotBePreparedFailsTheItemWithoutStarting() {
        when(projectRuns.bindToProjectWorkspace(any(), any(), any(), any(), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The project repository could not be prepared"));

        step.startNextItem(projectId);

        verify(transitions).failStart(projectId, itemId, SpecQueueFailureReason.PREFLIGHT_FAILED, SpecQueueEventType.FAILED);
        verify(client, never()).startWorkflow(any(), any(), any());
    }

    @Test
    void aSpecThatIsNotOnTheBaseBranchFailsTheItemWithoutStarting() {
        when(enrichment.enrich(any())).thenThrow(
                new WorkflowStartEnrichmentService.SpecUnavailableException(true, "Spec specs/a.md was not found", null));

        step.startNextItem(projectId);

        verify(transitions).failStart(projectId, itemId, SpecQueueFailureReason.PREFLIGHT_FAILED, SpecQueueEventType.FAILED);
        verify(projectRuns, never()).bindToProjectWorkspace(any(), any(), any(), any(), any());
        verify(client, never()).startWorkflow(any(), any(), any());
    }

    @Test
    void aSpecThatCannotBeReadYetIsRetriedOnTheNextTick() {
        when(enrichment.enrich(any())).thenThrow(new WorkflowStartEnrichmentService.SpecUnavailableException(false,
                "Spec specs/a.md could not be read", new IllegalStateException("clone failed")));

        step.startNextItem(projectId);

        verify(transitions).revertStart(projectId, itemId, RunnerPollErrorCodes.PREFLIGHT_UNAVAILABLE);
        verify(transitions, never()).failStart(any(), any(), any(), any());
        verify(client, never()).startWorkflow(any(), any(), any());
    }

    @Test
    void aRejectedStartEndsTheWorkspaceJob() {
        when(projectRuns.bindToProjectWorkspace(any(), any(), any(), any(), any())).thenReturn(Optional.of(bound));
        when(client.startWorkflow(any(), any(), any())).thenReturn(new StartResult.Rejected(200, "blocked by policy"));

        step.startNextItem(projectId);

        verify(projectRuns).runNotStarted(bound, "blocked by policy");
        verify(transitions).failStart(projectId, itemId, SpecQueueFailureReason.START_REJECTED, SpecQueueEventType.START_REJECTED);
    }

    @Test
    void aStartThatWasNotSentEndsTheWorkspaceJobAndIsRetried() {
        when(projectRuns.bindToProjectWorkspace(any(), any(), any(), any(), any())).thenReturn(Optional.of(bound));
        when(client.startWorkflow(any(), any(), any())).thenReturn(new StartResult.NotSent(NotSentReason.CONNECT_FAILED));

        step.startNextItem(projectId);

        verify(projectRuns).runNotStarted(eq(bound), anyString());
        verify(transitions).revertStart(projectId, itemId, RunnerPollErrorCodes.EMBABEL_UNAVAILABLE);
    }

    @Test
    void aStartWithUnknownOutcomeEndsTheWorkspaceJobAndFailsTheItem() {
        when(projectRuns.bindToProjectWorkspace(any(), any(), any(), any(), any())).thenReturn(Optional.of(bound));
        when(client.startWorkflow(any(), any(), any())).thenReturn(new StartResult.Ambiguous(AmbiguousReason.TIMEOUT));

        step.startNextItem(projectId);

        verify(projectRuns).runNotStarted(eq(bound), anyString());
        verify(transitions).failStart(projectId, itemId, SpecQueueFailureReason.START_OUTCOME_UNKNOWN, SpecQueueEventType.FAILED);
    }

    @Test
    void aClaimWithoutUserStartsAsTheRunnerItself() {
        when(transitions.claimNextItem(projectId)).thenReturn(Optional.of(new StartClaim(projectId, itemId, "wf", "a.md")));
        when(projectRuns.bindToProjectWorkspace(any(), any(), any(), any(), any())).thenReturn(Optional.empty());
        when(client.startWorkflow(eq("wf"), eq(enriched), isNull())).thenReturn(new StartResult.Started("run-1", "RUNNING", NOW));
        when(transitions.recordStarted(projectId, itemId, "run-1", "RUNNING", NOW)).thenReturn(true);

        step.startNextItem(projectId);

        verify(client).startWorkflow(eq("wf"), eq(enriched), isNull());
    }
}
