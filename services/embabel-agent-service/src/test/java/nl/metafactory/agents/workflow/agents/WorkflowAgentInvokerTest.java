package nl.metafactory.agents.workflow.agents;

import nl.metafactory.agents.a2a.client.A2AProviderClient;
import nl.metafactory.agents.a2a.client.A2AProviderClient.Status;
import nl.metafactory.agents.a2a.client.A2AProviderClients;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkflowAgentInvokerTest {

    final LocalCatalogAgentRunner runner = mock(LocalCatalogAgentRunner.class);
    final A2AProviderClients providers = mock(A2AProviderClients.class);
    final A2AProviderClient litellm = mock(A2AProviderClient.class);
    final AgentWorkflowProperties props = new AgentWorkflowProperties();
    final WorkflowAgentInvoker.Invocation context = new WorkflowAgentInvoker.Invocation("run-1", "acme", "alice");

    WorkflowAgentInvoker invoker(LocalCatalogAgentRunner localRunner) {
        return new WorkflowAgentInvoker(localRunner, providers, props);
    }

    @Test
    void localAgentsRunOnTheRuntimeForTheConfiguredTenantOrTheCustomer() {
        when(runner.run(any(), any(), eq("triage"), eq("alice"), eq("msg"), isNull())).thenReturn("local answer");
        assertThat(invoker(runner).invoke(AgentRef.local("triage"), "msg", context)).isEqualTo("local answer");
        verify(runner).run(org.mockito.ArgumentMatchers.startsWith("run-1:"), eq("acme"), eq("triage"), eq("alice"),
                eq("msg"), isNull());

        props.setTenant("local");
        invoker(runner).invoke(AgentRef.local("triage"), "msg", context);
        verify(runner).run(any(), eq("local"), eq("triage"), eq("alice"), eq("msg"), isNull());
    }

    @Test
    void everyLocalInvocationGetsItsOwnExecutionIdAndAWorkflowPrincipalWhenNoneIsKnown() {
        var ids = org.mockito.ArgumentCaptor.forClass(String.class);
        var anonymous = new WorkflowAgentInvoker.Invocation(null, "acme", null);
        invoker(runner).invoke(AgentRef.local("triage"), "msg", anonymous);
        invoker(runner).invoke(AgentRef.local("triage"), "msg", anonymous);
        verify(runner, org.mockito.Mockito.times(2)).run(ids.capture(), eq("acme"), eq("triage"), eq("workflow"),
                eq("msg"), isNull());
        assertThat(ids.getAllValues().get(0)).doesNotContain(":").isNotEqualTo(ids.getAllValues().get(1));
    }

    @Test
    void localInvocationFailuresPropagateAsSafeInvocationErrors() {
        when(runner.run(any(), any(), any(), any(), any(), any()))
                .thenThrow(new AgentInvocationException("Local agent triage not runnable: TENANT_FORBIDDEN"));
        assertThatThrownBy(() -> invoker(runner).invoke(AgentRef.local("triage"), "msg", context))
                .isInstanceOf(AgentInvocationException.class).hasMessageContaining("TENANT_FORBIDDEN");
    }

    @Test
    void a2aAgentsRunThroughTheProvidersSingleClient() {
        when(providers.find("litellm")).thenReturn(Optional.of(litellm));
        when(litellm.name()).thenReturn("LiteLLM");
        when(litellm.submitMessage(eq("qa-engineer"), eq("msg"), isNull(), eq(java.util.Map.of())))
                .thenReturn(new A2AProviderClient.SubmitResult(Status.OK, "verified", null, null));
        assertThat(invoker(runner).invoke(AgentRef.a2a("litellm", "qa-engineer"), "msg", context)).isEqualTo("verified");

        when(litellm.submitMessage(eq("software-developer"), any(), any(), any()))
                .thenReturn(new A2AProviderClient.SubmitResult(Status.INVALID, null, null, "-32600 Request not permitted (TENANT_FORBIDDEN)"));
        assertThatThrownBy(() -> invoker(runner).invoke(AgentRef.a2a("litellm", "software-developer"), "msg", context))
                .isInstanceOf(AgentInvocationException.class).hasMessageContaining("TENANT_FORBIDDEN");
        assertThatThrownBy(() -> invoker(runner).invoke(AgentRef.a2a("unknown", "x"), "msg", context))
                .hasMessageContaining("not configured");
    }

    @Test
    void aWorkflowRunPassesItsScopeToLocalAgentsAndOnlyTheRunIdToA2AAgents() {
        var scope = new nl.metafactory.agents.workflowrun.WorkflowRunScope("wf-1", "run-7", null);
        var bound = new WorkflowAgentInvoker.Invocation("run-7", "acme", "alice", scope);
        when(runner.run(any(), any(), any(), any(), any(), eq(scope))).thenReturn("wrote files");
        assertThat(invoker(runner).invoke(AgentRef.local("dev"), "msg", bound)).isEqualTo("wrote files");

        when(providers.find("litellm")).thenReturn(Optional.of(litellm));
        when(litellm.submitMessage(eq("software-developer"), eq("msg"), isNull(),
                eq(java.util.Map.of("x-openjcockpit-workflow-run", "run-7"))))
                .thenReturn(new A2AProviderClient.SubmitResult(Status.OK, "done", null, null));
        assertThat(invoker(runner).invoke(AgentRef.a2a("litellm", "software-developer"), "msg", bound)).isEqualTo("done");
    }

    @Test
    void a2aAgentsAreCalledWithTheProvidersCallerIdentity() {
        when(providers.find("acme-gw")).thenReturn(Optional.of(litellm));
        when(litellm.callerAuthorization()).thenReturn(Optional.of("Bearer service-token"));
        when(litellm.submitMessage(eq("qa-engineer"), eq("msg"), eq("Bearer service-token"), eq(java.util.Map.of())))
                .thenReturn(new A2AProviderClient.SubmitResult(Status.OK, "verified", null, null));
        assertThat(invoker(runner).invoke(AgentRef.a2a("acme-gw", "qa-engineer"), "msg", context)).isEqualTo("verified");

        when(litellm.name()).thenReturn("Acme");
        when(litellm.callerAuthorization()).thenThrow(new IllegalStateException("token endpoint down"));
        assertThatThrownBy(() -> invoker(runner).invoke(AgentRef.a2a("acme-gw", "qa-engineer"), "msg", context))
                .isInstanceOf(AgentInvocationException.class).hasMessageContaining("caller token")
                .hasMessageNotContaining("token endpoint down");
    }

    // ---- A2A agents running as tasks (non-blocking send, polled) ----

    final java.util.concurrent.atomic.AtomicReference<java.time.Instant> now =
            new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.parse("2026-12-10T10:00:00Z"));
    final java.time.Clock clock = new java.time.Clock() {
        @Override
        public java.time.ZoneId getZone() {
            return java.time.ZoneOffset.UTC;
        }

        @Override
        public java.time.Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public java.time.Instant instant() {
            return now.get();
        }
    };
    final java.util.List<String> stopping = new java.util.ArrayList<>();
    final java.util.concurrent.atomic.AtomicBoolean stopRequested = new java.util.concurrent.atomic.AtomicBoolean();
    final AgentRunObserver observer = new AgentRunObserver() {
        @Override
        public boolean stopRequested() {
            return stopRequested.get();
        }

        @Override
        public void stopping(String message) {
            stopping.add(message);
        }
    };

    WorkflowAgentInvoker polling() {
        when(providers.find("litellm")).thenReturn(Optional.of(litellm));
        when(litellm.name()).thenReturn("LiteLLM");
        when(litellm.id()).thenReturn("litellm");
        return new WorkflowAgentInvoker(runner, providers, props, clock, d -> now.set(now.get().plus(d)));
    }

    static A2AProviderClient.TaskView task(String state) {
        return new A2AProviderClient.TaskView("t-1", state, null, "", "", null);
    }

    static A2AProviderClient.TaskResult ok(A2AProviderClient.TaskView task) {
        return new A2AProviderClient.TaskResult(Status.OK, task, null);
    }

    String run(WorkflowAgentInvoker invoker) {
        return invoker.invoke(AgentRef.a2a("litellm", "software-developer"), "msg", context, observer);
    }

    void submitted() {
        when(litellm.submitMessage(eq("software-developer"), eq("msg"), any(), any()))
                .thenReturn(new A2AProviderClient.SubmitResult(Status.OK, null, task("submitted"), null));
    }

    @Test
    void aTaskIsPolledUntilItCompletesWithAFreshCallerTokenEachTime() {
        var invoker = polling();
        submitted();
        when(litellm.callerAuthorization()).thenReturn(Optional.of("Bearer a"), Optional.of("Bearer b"),
                Optional.of("Bearer c"));
        when(litellm.getTask("software-developer", "t-1", "Bearer b")).thenReturn(ok(task("working")));
        when(litellm.getTask("software-developer", "t-1", "Bearer c")).thenReturn(ok(
                new A2AProviderClient.TaskView("t-1", "completed", null, "", "wrote the code", null)));

        assertThat(run(invoker)).isEqualTo("wrote the code");
        assertThat(now.get()).isEqualTo(java.time.Instant.parse("2026-12-10T10:00:04Z")); // two 2s polls
        assertThat(stopping).isEmpty();
    }

    @Test
    void stoppingTheRunCancelsTheTaskShowsTheCooldownAndEndsCancelled() {
        var invoker = polling();
        submitted();
        stopRequested.set(true);
        when(litellm.cancelTask("software-developer", "t-1", null)).thenReturn(ok(new A2AProviderClient.TaskView("t-1",
                "working", "CANCEL_REQUESTED", "Cancel requested; the agent stops after its current model call", "", null)));
        when(litellm.getTask("software-developer", "t-1", null)).thenReturn(ok(task("canceled")));

        assertThatThrownBy(() -> run(invoker)).isInstanceOf(java.util.concurrent.CancellationException.class);
        assertThat(stopping).containsExactly("Stop requested: cancelling agent software-developer",
                "Agent software-developer: Cancel requested; the agent stops after its current model call");
        verify(litellm, org.mockito.Mockito.times(1)).cancelTask(any(), any(), any());
    }

    @Test
    void aStopThatCancelsAtOnceNeedsNoPoll() {
        var invoker = polling();
        submitted();
        stopRequested.set(true);
        when(litellm.cancelTask("software-developer", "t-1", null)).thenReturn(ok(task("canceled")));

        assertThatThrownBy(() -> run(invoker)).isInstanceOf(java.util.concurrent.CancellationException.class);
        verify(litellm, org.mockito.Mockito.never()).getTask(any(), any(), any());
    }

    @Test
    void aStoppedRunEndsCancelledEvenWhenTheTaskFinishedMeanwhile() {
        var invoker = polling();
        submitted();
        stopRequested.set(true);
        when(litellm.cancelTask(any(), any(), any())).thenReturn(new A2AProviderClient.TaskResult(Status.INVALID, null,
                "-32002 Task cannot be canceled"));
        when(litellm.getTask(any(), any(), any())).thenReturn(ok(task("completed")));

        assertThatThrownBy(() -> run(invoker)).isInstanceOf(java.util.concurrent.CancellationException.class);
    }

    @Test
    void anAgentRunningPastTheTimeoutIsCancelledAndFails() {
        props.getA2aTasks().setTimeout(java.time.Duration.ofSeconds(3));
        var invoker = polling();
        submitted();
        when(litellm.getTask(any(), any(), any())).thenReturn(ok(task("working")));
        when(litellm.cancelTask(any(), any(), any())).thenReturn(ok(task("canceled")));

        assertThatThrownBy(() -> run(invoker)).isInstanceOf(AgentInvocationException.class)
                .hasMessageContaining("timed out after PT3S");
        assertThat(stopping).isEmpty();
    }

    @Test
    void aTaskThatCompletesBeforeItsTimeoutCancelTakesEffectKeepsItsReply() {
        props.getA2aTasks().setTimeout(java.time.Duration.ofSeconds(1));
        var invoker = polling();
        submitted();
        when(litellm.getTask(any(), any(), any())).thenReturn(ok(task("working")),
                ok(new A2AProviderClient.TaskView("t-1", "completed", null, "", "just in time", null)));
        when(litellm.cancelTask(any(), any(), any())).thenReturn(new A2AProviderClient.TaskResult(Status.NOT_FOUND,
                null, "-32001 Task not found"));

        assertThat(run(invoker)).isEqualTo("just in time");
    }

    @Test
    void aFailedTaskFailsTheStepWithTheAgentsSafeSummary() {
        var invoker = polling();
        submitted();
        when(litellm.getTask(any(), any(), any())).thenReturn(ok(new A2AProviderClient.TaskView("t-1", "failed", null,
                "Request blocked by guardrail", "", "GUARDRAIL_VIOLATION")));

        assertThatThrownBy(() -> run(invoker)).isInstanceOf(AgentInvocationException.class)
                .hasMessage("A2A agent software-developer at LiteLLM failed: failed: Request blocked by guardrail "
                        + "(GUARDRAIL_VIOLATION)");
    }

    @Test
    void aRuntimeShutdownCooldownIsReportedOnceThenItsFailureFailsTheStep() {
        var invoker = polling();
        submitted();
        var draining = ok(new A2AProviderClient.TaskView("t-1", "working", "RUNTIME_SHUTDOWN", "", "", null));
        when(litellm.getTask(any(), any(), any())).thenReturn(draining, draining,
                ok(new A2AProviderClient.TaskView("t-1", "failed", null, "", "", "RUNTIME_SHUTDOWN")));

        assertThatThrownBy(() -> run(invoker)).isInstanceOf(AgentInvocationException.class)
                .hasMessageEndingWith("failed: failed (RUNTIME_SHUTDOWN)");
        assertThat(stopping).containsExactly("Agent software-developer is stopping (RUNTIME_SHUTDOWN)");
    }

    @Test
    void briefOutagesWhilePollingAreToleratedButALongOneFailsTheStep() {
        var invoker = polling();
        submitted();
        var down = new A2AProviderClient.TaskResult(Status.UNAVAILABLE, null, "unreachable or timed out");
        when(litellm.getTask(any(), any(), any())).thenReturn(down, down, ok(task("working")),
                ok(new A2AProviderClient.TaskView("t-1", "completed", null, "", "survived", null)));
        assertThat(run(invoker)).isEqualTo("survived");

        props.getA2aTasks().setUnreachableTimeout(java.time.Duration.ofSeconds(5));
        when(litellm.getTask(any(), any(), any())).thenReturn(down);
        assertThatThrownBy(() -> run(invoker)).isInstanceOf(AgentInvocationException.class)
                .hasMessageContaining("unreachable for PT5S: unreachable or timed out");
    }

    @Test
    void aCancelThatCannotBeDeliveredIsRetried() {
        var invoker = polling();
        submitted();
        stopRequested.set(true);
        when(litellm.cancelTask(any(), any(), any())).thenReturn(
                new A2AProviderClient.TaskResult(Status.UNAVAILABLE, null, "down"), ok(task("canceled")));

        assertThatThrownBy(() -> run(invoker)).isInstanceOf(java.util.concurrent.CancellationException.class);
        verify(litellm, org.mockito.Mockito.times(2)).cancelTask(any(), any(), any());
        assertThat(stopping).containsExactly("Stop requested: cancelling agent software-developer");
    }

    @Test
    void aTaskAskingForInputIsCancelledBecauseAWorkflowCannotAnswer() {
        var invoker = polling();
        submitted();
        when(litellm.getTask(any(), any(), any())).thenReturn(ok(task("input-required")));
        when(litellm.cancelTask(any(), any(), any())).thenReturn(ok(task("canceled")));

        assertThatThrownBy(() -> run(invoker)).isInstanceOf(AgentInvocationException.class)
                .hasMessageContaining("asked for input (canceled)");
    }

    @Test
    void aCancelThatIsNeverConfirmedIsGivenUpOnAfterTheCancelTimeout() {
        var invoker = polling();
        submitted();
        stopRequested.set(true);
        var stillStopping = ok(new A2AProviderClient.TaskView("t-1", "working", "CANCEL_REQUESTED", "", "", null));
        when(litellm.cancelTask(any(), any(), any())).thenReturn(stillStopping);
        when(litellm.getTask(any(), any(), any())).thenReturn(stillStopping);

        assertThatThrownBy(() -> run(invoker)).isInstanceOf(java.util.concurrent.CancellationException.class);
        assertThat(now.get()).isAfter(java.time.Instant.parse("2026-12-10T10:01:00Z"));
    }

    @Test
    void aTaskTheAgentCanceledOrThatVanishedFailsTheStep() {
        var invoker = polling();
        submitted();
        when(litellm.getTask(any(), any(), any())).thenReturn(ok(task("canceled")));
        assertThatThrownBy(() -> run(invoker)).hasMessageContaining("canceled by the agent");

        when(litellm.getTask(any(), any(), any())).thenReturn(new A2AProviderClient.TaskResult(Status.NOT_FOUND, null,
                "-32001 Task not found"));
        assertThatThrownBy(() -> run(invoker)).isInstanceOf(AgentInvocationException.class)
                .hasMessageContaining("task t-1 NOT_FOUND -32001 Task not found");

        when(litellm.getTask(any(), any(), any())).thenReturn(new A2AProviderClient.TaskResult(Status.INVALID, null,
                null));
        assertThatThrownBy(() -> run(invoker)).hasMessageEndingWith("task t-1 INVALID");
    }

    @Test
    void anInterruptedWaitStopsTheStepAndKeepsTheInterrupt() {
        when(providers.find("litellm")).thenReturn(Optional.of(litellm));
        submitted();
        var invoker = new WorkflowAgentInvoker(runner, providers, props, clock, d -> {
            throw new InterruptedException();
        });

        assertThatThrownBy(() -> run(invoker)).isInstanceOf(java.util.concurrent.CancellationException.class);
        assertThat(Thread.interrupted()).isTrue();
    }

    @Test
    void aTaskWithoutStatusTextStillReportsWhyItIsStopping() {
        var invoker = polling();
        submitted();
        when(litellm.getTask(any(), any(), any())).thenReturn(
                ok(new A2AProviderClient.TaskView("t-1", "working", "CANCEL_REQUESTED", "", "", null)),
                ok(task("canceled")));

        assertThatThrownBy(() -> run(invoker)).hasMessageContaining("canceled by the agent");
        assertThat(stopping).containsExactly("Agent software-developer is stopping (CANCEL_REQUESTED)");
    }

    @Test
    void providersWithoutTaskSupportFallBackToTheBlockingSend() {
        A2AProviderClient plain = new A2AProviderClient() {
            public String id() { return "plain"; }
            public String name() { return "Plain"; }
            public boolean configured() { return true; }
            public Listing listAgents() { return null; }
            public CardResult agentCard(String agentName) { return null; }
            public MessageResult sendMessage(String agentName, String text, String callerAuthorization) {
                return new MessageResult(Status.OK, "blocking answer", null);
            }
        };

        assertThat(plain.submitMessage("a", "hi", null, java.util.Map.of()))
                .isEqualTo(new A2AProviderClient.SubmitResult(Status.OK, "blocking answer", null, null));
        assertThat(plain.getTask("a", "t", null).status()).isEqualTo(Status.INVALID);
        assertThat(plain.cancelTask("a", "t", null).status()).isEqualTo(Status.INVALID);
        assertThat(AgentRunObserver.NONE.stopRequested()).isFalse();
        AgentRunObserver.NONE.stopping("ignored");
    }

    @Test
    void taskViewsClassifyTheirState() {
        assertThat(task("rejected").terminal()).isTrue();
        assertThat(task("auth-required").needsInput()).isTrue();
        assertThat(task("working").terminal()).isFalse();
        assertThat(new A2AProviderClient.TaskView("t", "completed", "CANCEL_REQUESTED", "", "", null).stopping())
                .isFalse();
    }
}
