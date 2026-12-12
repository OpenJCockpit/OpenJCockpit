package nl.metafactory.aicontrol.service;

import nl.metafactory.aicontrol.client.EmbabelAgentClient;
import nl.metafactory.aicontrol.client.WorkflowStartInputDto;
import nl.metafactory.aicontrol.client.WorkflowStartResponseDto;
import nl.metafactory.aicontrol.config.SecurityConfig;
import nl.metafactory.aicontrol.model.Project;
import nl.metafactory.aicontrol.repository.ProjectRepository;
import nl.metafactory.common.oauth.ClientCredentialsTokens;
import nl.metafactory.common.security.CurrentUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Starts a dashboard workflow run on a project inside a git workspace shared by all of the run's agents:
 * <ol>
 *   <li>the project repository is cloned in the git MCP server and a branch named after the workflow and
 *       the run's job is created (synchronously, before any agent runs);</li>
 *   <li>embabel issues — to ai-control's service identity — a single-use ticket for that workspace, this
 *       workflow and the starting user;</li>
 *   <li>the run is started with the user's own token (policy and run attribution stay the user's) and the
 *       ticket, which binds it to the workspace;</li>
 *   <li>embabel commits and pushes a checkpoint after every agent; ai-control makes the final commit and
 *       push when the run ends.</li>
 * </ol>
 * The spec-queue runner uses the same workspace and ticket ({@link #bindToProjectWorkspace}) for the user who
 * queued the item, and starts the run with its own runner token on that user's behalf.
 * Runs without a project (or with a project without repository) start as before, without a workspace.
 * Without Keycloak ({@code ENABLE_KEYCLOAK=false}) the ticket is requested without a service token.
 */
@Service
public class ProjectWorkflowRunService {

    private static final Logger log = LoggerFactory.getLogger(ProjectWorkflowRunService.class);
    private static final String UNKNOWN = "unknown";
    private static final int MAX_SPEC_REF = 500;

    private final ProjectRepository projects;
    private final GitWorkspaceJobService jobs;
    private final EmbabelAgentClient client;
    private final ClientCredentialsTokens serviceTokens;
    private final boolean keycloak;

    public ProjectWorkflowRunService(ProjectRepository projects, GitWorkspaceJobService jobs, EmbabelAgentClient client,
                                     @Qualifier("jobServiceTokens") ClientCredentialsTokens serviceTokens,
                                     @Value("${" + SecurityConfig.KEYCLOAK_ENABLED + ":true}") boolean keycloak) {
        this.projects = projects;
        this.jobs = jobs;
        this.client = client;
        this.serviceTokens = serviceTokens;
        this.keycloak = keycloak;
    }

    /**
     * A git workspace prepared for one run and the start input that binds the run to it (the ticket). The
     * run itself is not started yet: the caller starts it and then reports {@link #runStarted} or
     * {@link #runNotStarted}.
     */
    public record BoundStart(GitWorkspaceJobService.PreparedWorkspace workspace, WorkflowStartInputDto input) {
    }

    /**
     * Starts {@code workflowId} on the input's project in a git workspace; empty when the input names no
     * project with a repository (the caller then starts a plain run). {@code selectedSpec} is the spec the
     * user picked (its name), recorded on the job.
     */
    public Optional<WorkflowStartResponseDto> startOnProjectWorkspace(String workflowId, String selectedSpec,
                                                                     WorkflowStartInputDto input) {
        Optional<Project> project = projectOf(input.projectId());
        if (project.isEmpty()) {
            return Optional.empty();
        }
        // A workflow without agents cannot run. Say so before a job and a branch are created for it, and
        // before the repository is touched (the agent service blocks it too, but only after the workspace
        // is prepared, and a repository problem would then hide the real reason).
        Optional<WorkflowStartResponseDto> notRunnable = client.getWorkflow(workflowId)
                .filter(w -> w.agentIds() == null || w.agentIds().isEmpty())
                .map(w -> new WorkflowStartResponseDto(workflowId, null, "BLOCKED", Instant.now(),
                        hasAgentNode(workflowId)
                                ? "Workflow '" + workflowId + "' has a graph that is not executable yet: only a chain of agents "
                                        + "with at most one approval is supported. Remove branches, joins and extra approvals."
                                : "Workflow '" + workflowId + "' has no agents; add an agent in Design → Graph and save the graph."));
        if (notRunnable.isPresent()) {
            return notRunnable;
        }

        BoundStart bound = bind(project.get(), workflowId, selectedSpec, input, CurrentUser.subject(),
                CurrentUser.username());

        WorkflowStartResponseDto response;
        try {
            response = client.startWorkflow(workflowId, bound.input());
        } catch (RuntimeException e) {
            runNotStarted(bound, e.getClass().getSimpleName());
            throw e;
        }
        if (response == null || response.executionId() == null) {
            runNotStarted(bound, response == null ? null : response.message());
            return Optional.ofNullable(response);
        }
        runStarted(bound, workflowId, response.executionId());
        GitWorkspaceJobService.PreparedWorkspace workspace = bound.workspace();
        String message = (response.message() == null ? "Workflow started" : response.message())
                + " — working on branch " + workspace.branch();
        return Optional.of(new WorkflowStartResponseDto(response.workflowId(), response.executionId(), response.status(),
                response.startedAt(), message));
    }

    /**
     * Prepares the git workspace of a run of {@code workflowId} on the input's project and has embabel issue
     * a ticket that only a start by {@code subject} can redeem; empty when the input names no project with a
     * repository. {@code username} is recorded on the job as the user the run (and its commits) is for. Used
     * for dashboard starts (the signed-in user) and spec-queue starts (the user who queued the item).
     *
     * @throws ResponseStatusException when the workspace cannot be prepared or the ticket not issued
     */
    public Optional<BoundStart> bindToProjectWorkspace(String workflowId, String selectedSpec, WorkflowStartInputDto input,
                                                       String subject, String username) {
        return projectOf(input.projectId())
                .map(project -> bind(project, workflowId, selectedSpec, input, subject, username));
    }

    private BoundStart bind(Project project, String workflowId, String selectedSpec, WorkflowStartInputDto input,
                            String subject, String username) {
        if (subject == null || subject.isBlank() || UNKNOWN.equals(subject)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "A workflow run on a project needs a signed-in user");
        }
        String authorization = serviceAuthorization();

        GitWorkspaceJobService.PreparedWorkspace workspace;
        try {
            workspace = jobs.prepareWorkflowRunWorkspace(project.getId(), workflowId, specRef(workflowId, selectedSpec),
                    username);
        } catch (GitWorkspaceException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "The project repository could not be prepared: " + e.getMessage());
        }

        String ticket;
        try {
            ticket = client.issueGitWorkspaceTicketAs(authorization, new EmbabelAgentClient.GitWorkspaceTicketRequest(
                    workspace.workspaceKey(), workspace.repositoryUrl(), workspace.branch(), workflowId, subject));
        } catch (RuntimeException e) {
            log.warn("git workspace ticket for {} could not be issued: {}", workspace.workspaceKey(), e.getClass().getSimpleName());
            jobs.workflowRunNotStarted(workspace.jobId(), "the run could not be bound to its git workspace");
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The run could not be bound to its git workspace");
        }
        return new BoundStart(workspace, input.withGitWorkspaceTicket(ticket));
    }

    /** The bound run started: its job follows the run and makes the final commit and push when it ends. */
    public void runStarted(BoundStart bound, String workflowId, String runId) {
        GitWorkspaceJobService.PreparedWorkspace workspace = bound.workspace();
        log.info("workflow.run.on-workspace workflowId={} runId={} job={} branch={}", workflowId, runId,
                workspace.jobId(), workspace.branch());
        jobs.finishWorkflowRunAsync(workspace, runId);
    }

    /** The bound run did not start: its job ends, and so does the workspace's credential access. */
    public void runNotStarted(BoundStart bound, String reason) {
        jobs.workflowRunNotStarted(bound.workspace().jobId(), reason);
    }

    private Optional<Project> projectOf(String projectId) {
        if (projectId == null || projectId.isBlank()) {
            return Optional.empty();
        }
        try {
            return projects.findById(UUID.fromString(projectId))
                    .filter(p -> p.getGitUrl() != null && !p.getGitUrl().isBlank());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private String serviceAuthorization() {
        if (!keycloak) {
            return null;
        }
        try {
            return serviceTokens.authorization().orElseThrow(() -> new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "Git workspaces are not configured: ai-control has no service identity"));
        } catch (ResponseStatusException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "ai-control's service identity token could not be obtained");
        }
    }

    /** The selected spec's name as the job's reference; the workflow when none (or a full spec text) was given. */
    static String specRef(String workflowId, String selectedSpec) {
        if (selectedSpec == null || selectedSpec.isBlank() || selectedSpec.contains("\n")
                || selectedSpec.length() > MAX_SPEC_REF) {
            return "workflow:" + workflowId;
        }
        return selectedSpec.trim();
    }

    /**
     * An agent-less projection ({@code agentIds} empty) means either no agent nodes or a graph the run loop
     * cannot execute yet; the graph tells them apart so the block names the right cause.
     */
    private boolean hasAgentNode(String workflowId) {
        return client.getWorkflowGraph(workflowId)
                .map(g -> g.get("nodes"))
                .filter(java.util.Collection.class::isInstance)
                .map(n -> (java.util.Collection<?>) n)
                .map(nodes -> nodes.stream().anyMatch(n -> n instanceof java.util.Map<?, ?> m && "agent".equals(m.get("type"))))
                .orElse(false);
    }
}
