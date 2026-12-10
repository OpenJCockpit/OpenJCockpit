package nl.metafactory.agents.workflow.agents;

import nl.metafactory.agents.workflowrun.WorkflowRunScope;
import nl.metafactory.agents.workflowrun.WorkflowRunScopes;

import nl.metafactory.agents.a2a.client.A2AProviderClient;
import nl.metafactory.agents.a2a.client.A2AProviderClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;

/**
 * Runs one agent a workflow references and returns its text output. Local agents run on the agent runtime
 * ({@link LocalCatalogAgentRunner}); A2A agents run at their provider through that provider's single
 * {@link A2AProviderClient}, authenticated with the provider's caller identity (client credentials).
 * Nothing runs in this process.
 *
 * <p>An A2A agent that supports tasks is started without waiting ({@code message/send} with
 * {@code blocking=false}) and polled ({@code tasks/get}) until it finishes, so a long run never hits an HTTP read
 * timeout. When the workflow run is stopped, or the agent exceeds {@code a2a-tasks.timeout}, its task is cancelled
 * ({@code tasks/cancel}); while it winds down the {@link AgentRunObserver} hears why. An agent without task support
 * answers the send directly, as before.
 */
@Component
public class WorkflowAgentInvoker {

    private static final Logger log = LoggerFactory.getLogger(WorkflowAgentInvoker.class);

    /** Waits between polls; interruptible. */
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final LocalCatalogAgentRunner localRunner;
    private final A2AProviderClients providers;
    private final AgentWorkflowProperties properties;
    private final Clock clock;
    private final Sleeper sleeper;

    @Autowired
    public WorkflowAgentInvoker(LocalCatalogAgentRunner localRunner, A2AProviderClients providers,
                                AgentWorkflowProperties properties) {
        this(localRunner, providers, properties, Clock.systemUTC(), Thread::sleep);
    }

    WorkflowAgentInvoker(LocalCatalogAgentRunner localRunner, A2AProviderClients providers,
                         AgentWorkflowProperties properties, Clock clock, Sleeper sleeper) {
        this.localRunner = localRunner;
        this.providers = providers;
        this.properties = properties;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    /**
     * Run correlation and identity for one agent invocation; never contains message content.
     * {@code workflow} is the workflow run (and its git workspace, if any) the agent runs in, or null.
     */
    public record Invocation(String runId, String customerId, String principal, WorkflowRunScope workflow) {
        public Invocation(String runId, String customerId, String principal) {
            this(runId, customerId, principal, null);
        }
    }

    public String invoke(AgentRef ref, String message, Invocation context) {
        return invoke(ref, message, context, AgentRunObserver.NONE);
    }

    /**
     * As {@link #invoke(AgentRef, String, Invocation)}; an A2A agent running as a task is cancelled once
     * {@code observer} reports the run was stopped.
     *
     * @throws CancellationException when the run was stopped and the agent's task cancelled
     */
    public String invoke(AgentRef ref, String message, Invocation context, AgentRunObserver observer) {
        return ref.source() == AgentRef.Source.LOCAL ? invokeLocal(ref, message, context)
                : invokeA2A(ref, message, context, observer);
    }

    private String invokeLocal(AgentRef ref, String message, Invocation context) {
        String tenant = properties.getTenant() != null && !properties.getTenant().isBlank()
                ? properties.getTenant() : context.customerId();
        // one id per invocation (a feedback re-run is a new invocation); the runtime runs an id at most once
        String executionId = (context.runId() == null ? "" : context.runId() + ":") + UUID.randomUUID();
        return localRunner.run(executionId, tenant, ref.agentId(),
                context.principal() == null ? "workflow" : context.principal(), message, context.workflow());
    }

    private String invokeA2A(AgentRef ref, String message, Invocation context, AgentRunObserver observer) {
        var client = providers.find(ref.provider())
                .orElseThrow(() -> new AgentInvocationException("A2A provider " + ref.provider() + " is not configured"));
        // A workflow run forwards only its run id; the agent service resolves workflow and git workspace from
        // its own registry (WorkflowRunScopes), so no caller can name either.
        Map<String, String> forwarded = context != null && context.workflow() != null
                ? Map.of(WorkflowRunScopes.RUN_HEADER, context.workflow().workflowRunId()) : Map.of();
        var result = client.submitMessage(ref.agentId(), message, authorization(client), forwarded);
        if (result.status() != A2AProviderClient.Status.OK) {
            throw failed(ref, client, result.status() + (result.error() == null ? "" : " " + result.error()));
        }
        if (result.task() == null) {
            return result.text();
        }
        log.info("a2a.task.started agent={} provider={} taskId={}", ref.agentId(), client.id(), result.task().id());
        return new TaskPoll(ref, client, observer).await(result.task());
    }

    private static String authorization(A2AProviderClient client) {
        try {
            return client.callerAuthorization().orElse(null);
        } catch (RuntimeException e) {
            throw new AgentInvocationException("Could not obtain a caller token for A2A provider " + client.name());
        }
    }

    private static AgentInvocationException failed(AgentRef ref, A2AProviderClient client, String detail) {
        return new AgentInvocationException("A2A agent " + ref.agentId() + " at " + client.name() + " failed: " + detail);
    }

    /** Why this invoker cancelled the task. */
    private enum CancelCause { STOPPED, TIMED_OUT, NEEDS_INPUT }

    /** Polls one task until it finishes, cancelling it when the run stops or the agent runs too long. */
    private final class TaskPoll {

        private final AgentRef ref;
        private final A2AProviderClient client;
        private final AgentRunObserver observer;
        private final AgentWorkflowProperties.A2aTasks limits = properties.getA2aTasks();
        private final Instant deadline = clock.instant().plus(limits.getTimeout());
        private CancelCause cancelled;
        private Instant cancelDeadline;
        private Instant unreachableSince;
        private String reportedStopping;

        TaskPoll(AgentRef ref, A2AProviderClient client, AgentRunObserver observer) {
            this.ref = ref;
            this.client = client;
            this.observer = observer;
        }

        String await(A2AProviderClient.TaskView task) {
            String id = task.id();
            while (true) {
                if (task.terminal()) {
                    return finish(task);
                }
                reportStopping(task);
                if (cancelled == null) {
                    CancelCause cause = observer.stopRequested() ? CancelCause.STOPPED
                            : task.needsInput() ? CancelCause.NEEDS_INPUT
                            : clock.instant().isAfter(deadline) ? CancelCause.TIMED_OUT : null;
                    if (cause != null) {
                        task = cancel(task, cause);
                        continue;
                    }
                } else if (clock.instant().isAfter(cancelDeadline)) {
                    log.warn("a2a.task.cancel-unconfirmed agent={} taskId={} after={}", ref.agentId(), id,
                            limits.getCancelTimeout());
                    throw end(task);
                }
                pause();
                var polled = client.getTask(ref.agentId(), id, authorization(client));
                if (polled.status() == A2AProviderClient.Status.OK) {
                    unreachableSince = null;
                    task = polled.task();
                } else if (polled.status() == A2AProviderClient.Status.UNAVAILABLE) {
                    unreachable(id, polled.error());
                } else {
                    throw failed(ref, client, "task " + id + " " + polled.status()
                            + (polled.error() == null ? "" : " " + polled.error()));
                }
            }
        }

        private A2AProviderClient.TaskView cancel(A2AProviderClient.TaskView task, CancelCause cause) {
            log.info("a2a.task.cancelling agent={} taskId={} cause={}", ref.agentId(), task.id(), cause);
            if (cause == CancelCause.STOPPED && cancelled == null && unreachableSince == null) {
                observer.stopping("Stop requested: cancelling agent " + ref.agentId());
            }
            var reply = client.cancelTask(ref.agentId(), task.id(), authorization(client));
            if (reply.status() == A2AProviderClient.Status.UNAVAILABLE) {
                unreachable(task.id(), reply.error());
                pause();
                return task; // try again next round
            }
            cancelled = cause;
            cancelDeadline = clock.instant().plus(limits.getCancelTimeout());
            // not cancelable / not found: it just finished; the next poll tells how
            return reply.status() == A2AProviderClient.Status.OK ? reply.task() : task;
        }

        private void reportStopping(A2AProviderClient.TaskView task) {
            if (task.stopping() && !task.stoppingReason().equals(reportedStopping)) {
                reportedStopping = task.stoppingReason();
                observer.stopping(task.statusText().isBlank()
                        ? "Agent " + ref.agentId() + " is stopping (" + task.stoppingReason() + ")"
                        : "Agent " + ref.agentId() + ": " + task.statusText());
            }
        }

        private void unreachable(String id, String error) {
            Instant now = clock.instant();
            if (unreachableSince == null) {
                unreachableSince = now;
            } else if (Duration.between(unreachableSince, now).compareTo(limits.getUnreachableTimeout()) > 0) {
                throw failed(ref, client, "task " + id + " unreachable for " + limits.getUnreachableTimeout()
                        + (error == null ? "" : ": " + error));
            }
        }

        private void pause() {
            try {
                sleeper.sleep(limits.getPollInterval());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CancellationException("Interrupted while waiting for agent " + ref.agentId());
            }
        }

        private String finish(A2AProviderClient.TaskView task) {
            if (cancelled == CancelCause.STOPPED) {
                throw end(task); // the run was stopped: however the task ended, the step ends with it
            }
            if (task.completed()) {
                return task.text(); // also when it finished before a timeout cancel took effect
            }
            if (task.canceled()) {
                throw end(task);
            }
            String detail = task.state() + (task.statusText().isBlank() ? "" : ": " + task.statusText())
                    + (task.reason() == null ? "" : " (" + task.reason() + ")");
            throw failed(ref, client, detail);
        }

        /**
         * Why the step ends without a reply: the task ended (or was given up on) after this invoker cancelled it, or
         * the agent cancelled it itself.
         */
        private RuntimeException end(A2AProviderClient.TaskView task) {
            return switch (cancelled) {
                case STOPPED -> new CancellationException("Agent " + ref.agentId() + " stopped with the workflow run");
                case TIMED_OUT -> failed(ref, client, "timed out after " + limits.getTimeout() + "; its task was cancelled");
                case NEEDS_INPUT -> failed(ref, client, "it asked for input (" + task.state() + "), which a workflow cannot give");
                case null -> failed(ref, client, "its task was canceled by the agent");
            };
        }
    }
}
