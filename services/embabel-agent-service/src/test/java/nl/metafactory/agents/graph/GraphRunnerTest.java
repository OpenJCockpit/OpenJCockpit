package nl.metafactory.agents.graph;

import nl.metafactory.agents.approval.ApprovalDecisionAuditRepository;
import nl.metafactory.agents.approval.ApprovalDecisionService;
import nl.metafactory.agents.approval.ApprovalGateCoordinator;
import nl.metafactory.agents.approval.ApprovalGateRegistry;
import nl.metafactory.agents.approval.model.ApprovalDecisionCommand;
import nl.metafactory.agents.approval.model.ApprovalDecisionKind;
import nl.metafactory.agents.config.ApprovalGateProperties;
import nl.metafactory.agents.config.GraphExecutionProperties;
import nl.metafactory.agents.model.AgentRunRequest;
import nl.metafactory.agents.model.GraphRunSpec;
import nl.metafactory.agents.model.RunInitiator;
import nl.metafactory.agents.orchestration.AgentRunStore;
import nl.metafactory.agents.orchestration.AsyncPipelineRunner;
import nl.metafactory.agents.orchestration.EmbabelOrchestrator;
import nl.metafactory.agents.orchestration.PipelineStateCodec;
import nl.metafactory.agents.orchestration.RunCheckpoints;
import nl.metafactory.agents.persistence.InMemoryAgentRunPersistence;
import nl.metafactory.agents.workflow.DefinitionFileReadException;
import nl.metafactory.agents.workflow.agents.AgentInvocationException;
import nl.metafactory.agents.workflow.agents.AgentRef;
import nl.metafactory.agents.workflow.agents.AgentWorkflowProperties;
import nl.metafactory.agents.workflow.agents.WorkflowAgentInvoker;
import nl.metafactory.agents.workflowrun.WorkflowRunScopes;
import nl.metafactory.agents.workflowtrigger.WorkflowOrbRunner;
import nl.metafactory.agents.workflowtrigger.WorkflowTriggerCoordinator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;

import static nl.metafactory.agents.graph.GraphFixtures.otherwise;
import static nl.metafactory.agents.graph.GraphFixtures.when;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The graph interpreter end to end through {@link EmbabelOrchestrator}, with stubbed agents. */
class GraphRunnerTest {

    static final String A = "local:a";
    static final String B = "local:b";
    static final String C = "local:c";

    WorkflowAgentInvoker invoker;
    WorkflowOrbRunner orbs;
    RunCheckpoints checkpoints;
    AgentRunStore runStore;
    ApprovalGateRegistry registry;
    EmbabelOrchestrator orchestrator;
    ApprovalDecisionService decisions;
    GraphAgentPolicy policy = GraphAgentPolicy.ALLOW_ALL;
    GraphExecutionProperties properties = new GraphExecutionProperties();
    Map<String, Object> replies = new java.util.HashMap<>();
    List<String> messages = new ArrayList<>();

    @BeforeEach
    void setUp() {
        invoker = mock(WorkflowAgentInvoker.class);
        orbs = mock(WorkflowOrbRunner.class);
        checkpoints = mock(RunCheckpoints.class);
        when(checkpoints.afterAgent(any(), any(), any(), anyInt(), anyInt(), any())).thenReturn(Optional.empty());
        runStore = new AgentRunStore(new InMemoryAgentRunPersistence(), event -> { });
        registry = new ApprovalGateRegistry();
        when(invoker.invoke(any(), any(), any(), any())).thenAnswer(inv -> {
            AgentRef ref = inv.getArgument(0);
            messages.add(inv.getArgument(1));
            String key = ref.toString();
            Object reply = replies.getOrDefault(key, "output of " + key);
            if (reply instanceof RuntimeException failure) {
                throw failure;
            }
            return (String) reply;
        });
        rebuild();
    }

    private static int anyInt() {
        return org.mockito.ArgumentMatchers.anyInt();
    }

    /** Builds the orchestrator after a test changed policy or properties. */
    void rebuild() {
        var async = mock(AsyncPipelineRunner.class);
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(async).run(any());
        var gateProperties = new ApprovalGateProperties();
        var coordinator = new ApprovalGateCoordinator(registry, runStore, gateProperties);
        var scopes = new WorkflowRunScopes();
        var runner = new GraphRunner(runStore, invoker, new AgentWorkflowProperties(), new nl.metafactory.agents.orchestration.InMemoryAgentRunOutputs(),
                checkpoints, orbs, coordinator, scopes, (state, ref) -> policy.denial(state, ref), properties);
        orchestrator = new EmbabelOrchestrator(async, runStore, coordinator, registry, orbs,
                mock(WorkflowTriggerCoordinator.class), invoker, new AgentWorkflowProperties(),
                new nl.metafactory.agents.orchestration.InMemoryAgentRunOutputs(), scopes, checkpoints, runner);
        decisions = new ApprovalDecisionService(registry, runStore, mock(ApprovalDecisionAuditRepository.class), gateProperties, orchestrator);
    }

    AgentRunRequest request(Map<String, Object> graph) {
        List<String> agents = WorkflowGraphAgents.refs(graph);
        return new AgentRunRequest("acme", "Build a password reset", agents, "workflow:wf-1", "", null, null, null, null,
                "wf-1", "alice", RunInitiator.trigger("test"), List.of("wf-1"), new GraphRunSpec(graph, "test"));
    }

    String run(Map<String, Object> graph) {
        return orchestrator.start(request(graph)).runId();
    }

    List<String> events(String runId, String status) {
        return orchestrator.get(runId).events().stream().filter(e -> status.equals(e.status())).map(e -> e.agentId()).toList();
    }

    // ---- chain and messages ---------------------------------------------------------------------------------

    @Test
    void aChainGraphRunsInOrderAndSendsTheSameMessagesAsTheLinearLoop() {
        var graph = GraphFixtures.graph().agent("a", A).agent("b", B).output("out", "{{b.text}}")
                .edge("input", "a").edge("a", "b").edge("b", "out").build();

        String runId = run(graph);

        assertThat(orchestrator.get(runId).status()).isEqualTo("COMPLETED");
        assertThat(messages.get(0)).contains("# Workflow input", "Build a password reset").doesNotContain("# Output of");
        assertThat(messages.get(1)).contains("# Output of local:a", "output of local:a");
        assertThat(events(runId, "OK")).containsExactly("input#1", "a#1", "b#1", "out#1");
        assertThat(orchestrator.get(runId).events()).filteredOn(e -> "b#1".equals(e.agentId()) && "OK".equals(e.status()))
                .allSatisfy(e -> {
                    assertThat(e.nodeId()).isEqualTo("b");
                    assertThat(e.iteration()).isEqualTo(1);
                });
        assertThat(orchestrator.get(runId).nodeStates()).containsEntry("b", new nl.metafactory.agents.model.NodeRunState("OK", 1));
        verify(checkpoints).afterAgent(any(), eq("alice"), eq("a#1"), eq(2), eq(4), any());
    }

    /** Differential test (rollout step 2): a chain through the linear loop and through the interpreter behaves the same. */
    @Test
    void aChainRunsIdenticallyOnTheLinearLoopAndTheInterpreter() {
        replies.put(A, "analysis");
        replies.put(B, "design");
        var graph = GraphFixtures.graph().agent("a", A).agent("b", B).agent("c", C).output("out", "x")
                .edge("input", "a").edge("a", "b").edge("b", "c").edge("c", "out").build();
        var linear = new AgentRunRequest("acme", "Build a password reset", List.of(A, B, C), "workflow:wf-1", "", null, null, null,
                null, "wf-1", "alice", RunInitiator.trigger("test"), List.of("wf-1"));

        String linearRun = orchestrator.start(linear).runId();
        List<String> linearMessages = List.copyOf(messages);
        messages.clear();
        String graphRun = run(graph);

        assertThat(messages).isEqualTo(linearMessages);
        assertThat(orchestrator.get(graphRun).status()).isEqualTo(orchestrator.get(linearRun).status()).isEqualTo("COMPLETED");
        java.util.function.Function<String, List<String>> agentEvents = id -> orchestrator.get(id).events().stream()
                .filter(e -> e.agentId().startsWith("local:") || e.agentId().matches("[abc]#1"))
                .map(e -> e.status() + " " + e.title()).toList();
        assertThat(agentEvents.apply(graphRun)).isEqualTo(agentEvents.apply(linearRun));
    }

    // ---- differential tests for the other chain shapes the stage-1 planner accepts (item 8, step 1) -----------

    private AgentRunRequest linearRequest(List<String> agents, String gateAfter) {
        var gate = gateAfter == null ? null : new nl.metafactory.agents.approval.model.ApprovalGateConfig(true, gateAfter);
        return new AgentRunRequest("acme", "Build a password reset", agents, "workflow:wf-1", "", null, null, gate, null,
                "wf-1", "alice", RunInitiator.trigger("test"), List.of("wf-1"));
    }

    /** What an agent run looks like from outside, minus engine-specific node keys: status and title of the agent events. */
    private List<String> agentEvents(String runId) {
        return orchestrator.get(runId).events().stream()
                .filter(e -> !"AWAITING_APPROVAL".equals(e.status()))
                .filter(e -> e.agentId().startsWith("local:") || e.agentId().matches("[abc]#\\d+"))
                .map(e -> e.status() + " " + e.title()).toList();
    }

    @Test
    void aChainWithAnApprovalGateRunsIdenticallyOnBothEngines() {
        replies.put(A, "analysis");
        var graph = GraphFixtures.graph().agent("a", A).approval("review", "ok?", null).agent("b", B).output("out", "x")
                .edge("input", "a").edge("a", "review").edge("review", "approved", "b").edge("b", "out").build();

        String linearRun = orchestrator.start(linearRequest(List.of(A, B), A)).runId();
        assertThat(orchestrator.get(linearRun).status()).isEqualTo("AWAITING_APPROVAL");
        decisions.submit(linearRun, decide(ApprovalDecisionKind.ACCEPT, 1, null, null));
        List<String> linearMessages = List.copyOf(messages);
        messages.clear();

        String graphRun = run(graph);
        assertThat(orchestrator.get(graphRun).status()).isEqualTo("AWAITING_APPROVAL");
        decisions.submit(graphRun, decide(ApprovalDecisionKind.ACCEPT, 1, null, "review"));

        assertThat(messages).isEqualTo(linearMessages);
        assertThat(orchestrator.get(graphRun).status()).isEqualTo(orchestrator.get(linearRun).status()).isEqualTo("COMPLETED");
        assertThat(agentEvents(graphRun)).isEqualTo(agentEvents(linearRun));
    }

    @Test
    void aChainWithAChangesLoopRunsIdenticallyOnBothEngines() {
        replies.put(A, "draft");
        var graph = GraphFixtures.graph().agent("a", A).approval("review", "ok?", 2).agent("b", B).output("out", "x")
                .edge("input", "a").edge("a", "review").edge("review", "changes", "a").edge("review", "approved", "b")
                .edge("b", "out").build();

        String linearRun = orchestrator.start(linearRequest(List.of(A, B), A)).runId();
        decisions.submit(linearRun, decide(ApprovalDecisionKind.ACCEPT_WITH_COMMENTS, 1, "Add an expiry", null));
        decisions.submit(linearRun, decide(ApprovalDecisionKind.ACCEPT, 2, null, null));
        List<String> linearMessages = List.copyOf(messages);
        messages.clear();

        String graphRun = run(graph);
        decisions.submit(graphRun, decide(ApprovalDecisionKind.ACCEPT_WITH_COMMENTS, 1, "Add an expiry", "review"));
        decisions.submit(graphRun, decide(ApprovalDecisionKind.ACCEPT, 2, null, "review"));

        assertThat(messages).isEqualTo(linearMessages);
        assertThat(orchestrator.get(graphRun).status()).isEqualTo(orchestrator.get(linearRun).status()).isEqualTo("COMPLETED");
    }

    @Test
    void aRejectionEndsTheRunTheSameWayOnBothEngines() {
        var graph = GraphFixtures.graph().agent("a", A).approval("review", "ok?", null).agent("b", B).output("out", "x")
                .edge("input", "a").edge("a", "review").edge("review", "approved", "b").edge("b", "out").build();

        String linearRun = orchestrator.start(linearRequest(List.of(A, B), A)).runId();
        decisions.submit(linearRun, decide(ApprovalDecisionKind.DENY, 1, null, null));
        String graphRun = run(graph);
        decisions.submit(graphRun, decide(ApprovalDecisionKind.DENY, 1, null, "review"));

        assertThat(orchestrator.get(graphRun).status()).isEqualTo(orchestrator.get(linearRun).status()).isEqualTo("DENIED");
        assertThat(messages).hasSize(2);
    }

    @Test
    void aFailingAgentEndsTheRunTheSameWayOnBothEngines() {
        replies.put(B, new RuntimeException("boom"));
        var graph = GraphFixtures.graph().agent("a", A).agent("b", B).agent("c", C).output("out", "x")
                .edge("input", "a").edge("a", "b").edge("b", "c").edge("c", "out").build();

        String linearRun = orchestrator.start(linearRequest(List.of(A, B, C), null)).runId();
        List<String> linearMessages = List.copyOf(messages);
        messages.clear();
        String graphRun = run(graph);

        assertThat(messages).isEqualTo(linearMessages).hasSize(2);
        assertThat(orchestrator.get(graphRun).status()).isEqualTo(orchestrator.get(linearRun).status()).isEqualTo("FAILED");
    }

    @Test
    void promptsAreTemplatedAndFailWhenAReferenceIsNotAvailable() {
        var graph = GraphFixtures.graph().variable("tone", "formal")
                .agent("a", A, "Write {{$vars.tone}} text about {{input.prompt}} / {{input.text}}", null)
                .agent("b", B, "Review {{a.text}} and {{ghost.text}}", null)
                .edge("input", "a").edge("a", "b").build();

        String runId = run(graph);

        assertThat(messages.get(0)).isEqualTo("Write formal text about Build a password reset / Build a password reset");
        var stored = orchestrator.get(runId);
        assertThat(stored.status()).isEqualTo("FAILED");
        assertThat(stored.failureSummary()).isEqualTo("Graph node(s) failed: b");
        assertThat(stored.events()).anyMatch(e -> "FAILED".equals(e.status())
                && e.title().contains("{{ghost.text}}") && e.title().contains("node 'ghost' has not produced it"));
    }

    @Test
    void anUnknownVariableFailsTheNodeByName() {
        var graph = GraphFixtures.graph().agent("a", A, "{{$vars.missing}}", null).edge("input", "a").build();

        var stored = orchestrator.get(run(graph));

        assertThat(stored.events()).anyMatch(e -> e.title().contains("{{$vars.missing}}") && e.title().contains("no default"));
    }

    @Test
    void anAgentWithoutAReferenceFailsItsNode() {
        var graph = GraphFixtures.graph().agent("a", "not-a-ref").edge("input", "a").build();

        var stored = orchestrator.get(orchestrator.start(requestWithAgents(graph, List.of(A))).runId());

        assertThat(stored.events()).anyMatch(e -> "FAILED".equals(e.status()) && e.title().contains("no catalog agent reference"));
    }

    AgentRunRequest requestWithAgents(Map<String, Object> graph, List<String> agents) {
        var base = request(graph);
        return new AgentRunRequest(base.customerId(), base.specFile(), agents, base.requestedBy(), "", null, null, null, null,
                "wf-1", "alice", base.initiator(), base.chainAncestry(), base.graph());
    }

    @Test
    void theMessageStaysWithinTheBudgetKeepingTheNewestOutputs() {
        var props = new AgentWorkflowProperties();
        props.setMaxMessageChars(600);
        replies.put(A, "old ".repeat(200));
        replies.put(B, "new ".repeat(20));
        var runner = new GraphRunner(runStore, invoker, props, new nl.metafactory.agents.orchestration.InMemoryAgentRunOutputs(),
                checkpoints, orbs, new ApprovalGateCoordinator(registry, runStore, new ApprovalGateProperties()),
                new WorkflowRunScopes(), GraphAgentPolicy.ALLOW_ALL, properties);
        var async = mock(AsyncPipelineRunner.class);
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(async).run(any());
        var small = new EmbabelOrchestrator(async, runStore, null, registry, orbs, mock(WorkflowTriggerCoordinator.class), invoker,
                props, new nl.metafactory.agents.orchestration.InMemoryAgentRunOutputs(), new WorkflowRunScopes(), checkpoints, runner);
        var graph = GraphFixtures.graph().agent("a", A).agent("b", B).agent("c", C)
                .edge("input", "a").edge("a", "b").edge("b", "c").build();

        small.start(request(graph));

        String last = messages.get(2);
        assertThat(last.length()).isLessThanOrEqualTo(600);
        assertThat(last).contains("# Output of local:b").doesNotContain("# Output of local:a");
    }

    // ---- conditions and joins -------------------------------------------------------------------------------

    @Test
    void aConditionTakesTheFirstMatchingBranchAndSkipsTheOthers() {
        replies.put(A, "looks ok");
        var graph = GraphFixtures.graph().agent("a", A)
                .condition("gate", when("good", "{{a.text}} contains ok"), when("never", "1 == 1"), otherwise("else"))
                .agent("b", B).agent("c", C).output("out", "done")
                .edge("input", "a").edge("a", "gate").edge("gate", "good", "b").edge("gate", "else", "c")
                .edge("b", "out").edge("c", "out").build();

        String runId = run(graph);

        var stored = orchestrator.get(runId);
        assertThat(stored.status()).isEqualTo("COMPLETED");
        assertThat(events(runId, "OK")).contains("gate#1", "b#1", "out#1").doesNotContain("c#1");
        assertThat(events(runId, "SKIPPED")).containsExactly("c#1");
        assertThat(stored.nodeStates().get("c").status()).isEqualTo("SKIPPED");
        verify(invoker, times(2)).invoke(any(), any(), any(), any());
    }

    @Test
    void aConditionFallsBackToElseAndAnUnmatchedConditionEndsItsBranches() {
        replies.put(A, "no");
        var withElse = GraphFixtures.graph().agent("a", A)
                .condition("gate", when("good", "{{a.text}} == yes"), otherwise("else"))
                .agent("b", B).agent("c", C)
                .edge("input", "a").edge("a", "gate").edge("gate", "good", "b").edge("gate", "else", "c").build();
        var withoutElse = GraphFixtures.graph().agent("a", A)
                .condition("gate", when("good", "{{a.text}} == yes"))
                .agent("b", B).output("out", "x")
                .edge("input", "a").edge("a", "gate").edge("gate", "good", "b").edge("b", "out").build();

        String first = run(withElse);
        String second = run(withoutElse);

        assertThat(events(first, "OK")).contains("c#1").doesNotContain("b#1");
        assertThat(orchestrator.get(second).status()).isEqualTo("COMPLETED");
        assertThat(orchestrator.get(second).events()).anyMatch(e -> e.title().contains("no branch matched"));
        assertThat(events(second, "SKIPPED")).containsExactly("b#1", "out#1");
    }

    @Test
    void aBadConditionFailsTheNode() {
        var graph = GraphFixtures.graph()
                .condition("gate", when("good", "no operator here"), otherwise("else"))
                .output("out", "x").edge("input", "gate").edge("gate", "else", "out").build();

        var stored = orchestrator.get(orchestrator.start(requestWithAgents(graph, List.of(A))).runId());

        assertThat(stored.status()).isEqualTo("FAILED");
        assertThat(stored.events()).anyMatch(e -> "FAILED".equals(e.status()) && e.title().contains("Invalid condition"));
    }

    @Test
    void joinAnyRunsOnceOnTheFirstToken() {
        var graph = GraphFixtures.graph().agent("a", A).agent("b", B).agent("c", C, "", "any")
                .edge("input", "a").edge("input", "b").edge("a", "c").edge("b", "c").build();

        String runId = run(graph);

        assertThat(events(runId, "RUNNING")).containsExactly("a#1", "b#1", "c#1");
    }

    @Test
    void joinAllWaitsForEveryInputAndSeesBothOutputs() {
        var graph = GraphFixtures.graph().agent("a", A).agent("b", B).agent("c", C, "", "all")
                .edge("input", "a").edge("input", "b").edge("a", "c").edge("b", "c").build();

        run(graph);

        assertThat(messages).hasSize(3);
        assertThat(messages.get(2)).contains("# Output of local:a", "# Output of local:b");
    }

    @Test
    void joinAllRunsOnceWhenOneInputWasNotTaken() {
        replies.put(A, "yes");
        var graph = GraphFixtures.graph().agent("a", A)
                .condition("gate", when("left", "{{a.text}} == yes"), otherwise("right"))
                .agent("l", B).agent("r", C).output("out", "joined", "all")
                .edge("input", "a").edge("a", "gate").edge("gate", "left", "l").edge("gate", "right", "r")
                .edge("l", "out").edge("r", "out").build();

        String runId = run(graph);

        assertThat(orchestrator.get(runId).status()).isEqualTo("COMPLETED");
        assertThat(events(runId, "OK")).contains("out#1");
    }

    @Test
    void aJoinWhoseInputsAreAllSkippedIsSkippedItself() {
        replies.put(A, "no");
        var graph = GraphFixtures.graph().agent("a", A)
                .condition("gate", when("left", "{{a.text}} == yes"))
                .agent("l", B).agent("m", C).output("out", "x", "all")
                .edge("input", "a").edge("a", "gate").edge("gate", "left", "l").edge("l", "out").edge("gate", "left", "m").edge("m", "out").build();

        String runId = run(graph);

        assertThat(events(runId, "SKIPPED")).containsExactly("l#1", "m#1", "out#1");
        assertThat(orchestrator.get(runId).status()).isEqualTo("COMPLETED");
    }

    // ---- failures, policy -----------------------------------------------------------------------------------

    @Test
    void aFailedBranchEndsThereWhileTheOthersContinue() {
        replies.put(B, new AgentInvocationException("agent b unavailable"));
        var graph = GraphFixtures.graph().agent("a", A).agent("b", B).agent("c", C).output("out", "x")
                .edge("input", "a").edge("input", "b").edge("input", "c").edge("a", "out").edge("b", "out").edge("c", "out").build();

        String runId = run(graph);

        var stored = orchestrator.get(runId);
        assertThat(stored.status()).isEqualTo("COMPLETED_WITH_FAILURES");
        assertThat(stored.completedAt()).isNotNull();
        assertThat(events(runId, "FAILED")).containsExactly("b#1");
        assertThat(events(runId, "OK")).contains("a#1", "c#1", "out#1");
        assertThat(stored.nodeStates().get("b").status()).isEqualTo("FAILED");
    }

    @Test
    void aRunWhoseBranchesAllFailedFails() {
        replies.put(A, new AgentInvocationException("down"));
        var graph = GraphFixtures.graph().agent("a", A).agent("b", B).output("out", "x", "all")
                .edge("input", "a").edge("a", "b").edge("b", "out").build();

        String runId = run(graph);

        var stored = orchestrator.get(runId);
        assertThat(stored.status()).isEqualTo("FAILED");
        assertThat(stored.failureSummary()).isEqualTo("Graph node(s) failed: a");
        assertThat(events(runId, "SKIPPED")).containsExactly("b#1", "out#1");
        assertThat(orchestrator.get(runId).events()).anyMatch(e -> e.title().contains("an input failed"));
    }

    @Test
    void aJoinWithAFailedAndAnUntakenInputDoesNotRun() {
        replies.put(A, new AgentInvocationException("down"));
        var graph = GraphFixtures.graph().agent("a", A)
                .condition("gate", when("never", "1 == 2"))
                .output("out", "x", "all")
                .edge("input", "a").edge("input", "gate").edge("a", "out").edge("gate", "never", "out").build();

        String runId = run(graph);

        assertThat(orchestrator.get(runId).status()).isEqualTo("FAILED");
        assertThat(events(runId, "OK")).doesNotContain("out#1");
    }

    @Test
    void aDeniedAgentFailsOnlyItsOwnBranch() {
        policy = (state, ref) -> B.equals(ref) ? Optional.of("not allowed for this user") : Optional.empty();
        var graph = GraphFixtures.graph().agent("a", A).agent("b", B).agent("c", C).output("out", "x")
                .edge("input", "a").edge("input", "b").edge("input", "c").edge("a", "out").edge("b", "out").edge("c", "out").build();

        String runId = run(graph);

        var stored = orchestrator.get(runId);
        assertThat(stored.status()).isEqualTo("COMPLETED_WITH_FAILURES");
        assertThat(stored.events()).anyMatch(e -> "FAILED".equals(e.status())
                && e.title().equals("Agent local:b denied by policy: not allowed for this user"));
        verify(invoker, times(2)).invoke(any(), any(), any(), any());
    }

    @Test
    void aNodeBeyondTheIterationLimitFailsItsBranch() {
        replies.put(A, "again");
        var graph = GraphFixtures.graph().maxIterations(2).agent("a", A)
                .condition("gate", when("loop", "{{a.text}} == again"), otherwise("done"))
                .output("out", "x")
                .edge("input", "a").edge("a", "gate").edge("gate", "loop", "a").edge("gate", "done", "out").build();

        String runId = run(graph);

        var stored = orchestrator.get(runId);
        assertThat(events(runId, "RUNNING")).containsExactly("a#1", "a#2");
        assertThat(stored.events()).anyMatch(e -> "FAILED".equals(e.status()) && e.agentId().equals("a#3")
                && e.title().contains("exceeded the iteration limit of 2"));
        assertThat(stored.status()).isEqualTo("FAILED");
    }

    @Test
    void theServerCeilingCapsALoopWithoutALimitInTheGraph() {
        properties.setMaxIterationsCeiling(2);
        replies.put(A, "again");
        var graph = GraphFixtures.graph().agent("a", A)
                .condition("gate", when("loop", "{{a.text}} == again"), otherwise("done"))
                .edge("input", "a").edge("a", "gate").edge("gate", "loop", "a").build();

        String runId = run(graph);

        assertThat(events(runId, "RUNNING")).containsExactly("a#1", "a#2");
        assertThat(orchestrator.get(runId).status()).isEqualTo("FAILED");
    }

    @Test
    void anUnknownNodeTypeFailsItsNode() {
        var graph = GraphFixtures.graph().node("x", "llm", Map.of(), null).edge("input", "x").build();

        var stored = orchestrator.get(orchestrator.start(requestWithAgents(graph, List.of(A))).runId());

        assertThat(stored.events()).anyMatch(e -> "FAILED".equals(e.status()) && e.title().contains("Node type 'llm' cannot be executed"));
    }

    // ---- approvals ------------------------------------------------------------------------------------------

    private ApprovalDecisionCommand decide(ApprovalDecisionKind kind, int iteration, String comment, String nodeId) {
        return new ApprovalDecisionCommand(kind, iteration, comment, "reviewer", "sub-1", nodeId);
    }

    @Test
    void anApprovalNodeParksTheRunAndApprovingContinuesAlongApproved() {
        var graph = GraphFixtures.graph().agent("a", A).approval("review", "Check {{a.text}}", null).output("out", "done")
                .edge("input", "a").edge("a", "review").edge("review", "approved", "out").build();

        String runId = run(graph);

        assertThat(orchestrator.get(runId).status()).isEqualTo("AWAITING_APPROVAL");
        assertThat(registry.isParked(runId)).isTrue();
        assertThat(orchestrator.get(runId).events()).anyMatch(e -> "AWAITING_APPROVAL".equals(e.status())
                && e.agentId().equals("review#1") && e.title().contains("Check output of local:a"));
        assertThat(orchestrator.get(runId).nodeStates().get("review").status()).isEqualTo("AWAITING_APPROVAL");

        decisions.submit(runId, decide(ApprovalDecisionKind.ACCEPT, 1, null, "review"));

        assertThat(orchestrator.get(runId).status()).isEqualTo("COMPLETED");
        assertThat(events(runId, "OK")).contains("review#1", "out#1");
        assertThat(orchestrator.get(runId).events()).anyMatch(e -> e.title().equals("'review': approved by reviewer"));
    }

    @Test
    void anApprovalWithoutAPromptUsesADefaultAndADecisionWithoutANodeIdTargetsTheOpenGate() {
        var graph = GraphFixtures.graph().agent("a", A).approval("review", "", null).output("out", "done")
                .edge("input", "a").edge("a", "review").edge("review", "approved", "out").build();

        String runId = run(graph);
        decisions.submit(runId, decide(ApprovalDecisionKind.ACCEPT, 1, null, null));

        assertThat(orchestrator.get(runId).events()).anyMatch(e -> e.title().contains("Approval needed at 'review'"));
        assertThat(orchestrator.get(runId).status()).isEqualTo("COMPLETED");
    }

    @Test
    void aDecisionNamingTheWrongNodeIsRejected() {
        var graph = GraphFixtures.graph().agent("a", A).approval("review", "ok?", null).output("out", "done")
                .edge("input", "a").edge("a", "review").edge("review", "approved", "out").build();
        String runId = run(graph);

        assertThatThrownBy(() -> decisions.submit(runId, decide(ApprovalDecisionKind.ACCEPT, 1, null, "other")))
                .isInstanceOf(ResponseStatusException.class);

        assertThat(registry.isParked(runId)).isTrue();
        assertThat(orchestrator.get(runId).status()).isEqualTo("AWAITING_APPROVAL");
    }

    @Test
    void changesLoopBackToTheReviewedNodeWhichGetsTheFeedback() {
        replies.put(A, "draft");
        var graph = GraphFixtures.graph().maxIterations(5).agent("a", A).approval("review", "ok?", 2).output("out", "done")
                .edge("input", "a").edge("a", "review").edge("review", "changes", "a").edge("review", "approved", "out").build();

        String runId = run(graph);
        decisions.submit(runId, decide(ApprovalDecisionKind.ACCEPT_WITH_COMMENTS, 1, "Add an expiry", "review"));

        assertThat(orchestrator.get(runId).status()).isEqualTo("AWAITING_APPROVAL");
        assertThat(messages.get(1)).contains("# Reviewer feedback", "Add an expiry", "# Your previous output", "draft");
        assertThat(events(runId, "RUNNING")).contains("a#1", "a#2");
        assertThat(orchestrator.get(runId).events()).anyMatch(e -> e.title().contains("Re-running agent local:a with reviewer feedback"));
        assertThat(orchestrator.get(runId).events()).anyMatch(e -> e.agentId().equals("review#2") && "AWAITING_APPROVAL".equals(e.status()));

        decisions.submit(runId, decide(ApprovalDecisionKind.ACCEPT, 2, null, "review"));

        assertThat(orchestrator.get(runId).status()).isEqualTo("COMPLETED");
        assertThat(orchestrator.get(runId).nodeStates().get("a").iteration()).isEqualTo(2);
    }

    @Test
    void theDecisionOfAnApprovalNodeIsReadableDownstream() {
        var graph = GraphFixtures.graph().agent("a", A).approval("review", "ok?", 2)
                .agent("b", B, "{{review.decision}} by {{review.respondedBy}}: {{review.comment}}", null)
                .edge("input", "a").edge("a", "review").edge("review", "approved", "b").build();
        String runId = run(graph);

        decisions.submit(runId, decide(ApprovalDecisionKind.ACCEPT, 1, null, "review"));

        assertThat(messages.get(1)).isEqualTo("approved by reviewer: ");
    }

    @Test
    void severalApprovalNodesParkOneAfterTheOther() {
        var graph = GraphFixtures.graph().agent("a", A).approval("first", "one?", null).agent("b", B).approval("second", "two?", null)
                .output("out", "done")
                .edge("input", "a").edge("a", "first").edge("first", "approved", "b").edge("b", "second").edge("second", "approved", "out").build();

        String runId = run(graph);
        assertThat(orchestrator.get(runId).events()).anyMatch(e -> e.agentId().equals("first#1") && "AWAITING_APPROVAL".equals(e.status()));
        decisions.submit(runId, decide(ApprovalDecisionKind.ACCEPT, 1, null, "first"));

        assertThat(orchestrator.get(runId).status()).isEqualTo("AWAITING_APPROVAL");
        assertThat(orchestrator.get(runId).events()).anyMatch(e -> e.agentId().equals("second#1") && "AWAITING_APPROVAL".equals(e.status()));
        assertThatThrownBy(() -> decisions.submit(runId, decide(ApprovalDecisionKind.ACCEPT, 1, null, "first")))
                .isInstanceOf(ResponseStatusException.class);
        decisions.submit(runId, decide(ApprovalDecisionKind.ACCEPT, 1, null, "second"));
        assertThat(orchestrator.get(runId).status()).isEqualTo("COMPLETED");
    }

    @Test
    void aRejectionContinuesAlongAConnectedRejectedPortElseEndsTheRun() {
        var connected = GraphFixtures.graph().agent("a", A).approval("review", "ok?", null).agent("fix", B).output("out", "done")
                .edge("input", "a").edge("a", "review").edge("review", "approved", "out").edge("review", "rejected", "fix").edge("fix", "out").build();
        var unconnected = GraphFixtures.graph().agent("a", A).approval("review", "ok?", null).output("out", "done")
                .edge("input", "a").edge("a", "review").edge("review", "approved", "out").build();

        String first = run(connected);
        decisions.submit(first, decide(ApprovalDecisionKind.DENY, 1, null, "review"));
        String second = run(unconnected);
        decisions.submit(second, decide(ApprovalDecisionKind.DENY, 1, null, "review"));

        assertThat(orchestrator.get(first).status()).isEqualTo("COMPLETED");
        assertThat(events(first, "OK")).contains("fix#1", "out#1");
        assertThat(orchestrator.get(second).status()).isEqualTo("DENIED");
    }

    @Test
    void aParkedGraphRunSurvivesARestartAndResumesWithIdenticalOutputs() {
        var graph = GraphFixtures.graph().agent("a", A).approval("first", "one?", null).agent("b", B).approval("second", "two?", null)
                .output("out", "{{b.text}}")
                .edge("input", "a").edge("a", "first").edge("first", "approved", "b").edge("b", "second").edge("second", "approved", "out").build();
        String runId = run(graph);
        decisions.submit(runId, decide(ApprovalDecisionKind.ACCEPT, 1, null, "first"));

        // restart: the parked state goes through the codec and back
        var parked = registry.evict(runId);
        var restored = PipelineStateCodec.read(PipelineStateCodec.write(parked));
        registry.park(runId, restored);

        assertThat(restored.graph().openApprovalNode()).isEqualTo("second");
        assertThat(restored.gate()).isSameAs(restored.graph().approvals().get("second"));
        decisions.submit(runId, decide(ApprovalDecisionKind.ACCEPT, 1, null, "second"));
        assertThat(orchestrator.get(runId).status()).isEqualTo("COMPLETED");
        assertThat(restored.graph().latestField("out", "text")).isEqualTo("output of local:b");
    }

    // ---- output, orbs, cancellation, errors ----------------------------------------------------------------

    @Test
    void anOutputNodeWithAnObjectValueIsStoredAsJson() {
        var graph = GraphFixtures.graph().output("out", Map.of("k", "v")).edge("input", "out").build();

        String runId = orchestrator.start(requestWithAgents(graph, List.of(A))).runId();

        assertThat(orchestrator.get(runId).status()).isEqualTo("COMPLETED");
    }

    @Test
    void anOrbThatParksTheRunStopsTheLoopWhereItIs() {
        when(orbs.runOrbsAnchoredTo(any(), eq("a"))).thenReturn(true);
        var graph = GraphFixtures.graph().agent("a", A).agent("b", B).edge("input", "a").edge("a", "b").build();

        String runId = run(graph);

        assertThat(orchestrator.get(runId).status()).isEqualTo("RUNNING");
        verify(invoker, times(1)).invoke(any(), any(), any(), any());
    }

    @Test
    void anOrbBeforeTheFirstNodeCanParkTheRun() {
        when(orbs.runOrbsAnchoredTo(any(), eq(null))).thenReturn(true);
        var graph = GraphFixtures.graph().agent("a", A).edge("input", "a").build();

        String runId = run(graph);

        verify(invoker, times(0)).invoke(any(), any(), any(), any());
        assertThat(orchestrator.get(runId).status()).isEqualTo("RUNNING");
    }

    @Test
    void anOrbAfterAnApprovalDecisionCanParkTheRun() {
        var graph = GraphFixtures.graph().agent("a", A).approval("review", "ok?", null).output("out", "x")
                .edge("input", "a").edge("a", "review").edge("review", "approved", "out").build();
        String runId = run(graph);
        when(orbs.runOrbsAnchoredTo(any(), eq("review"))).thenReturn(true);

        decisions.submit(runId, decide(ApprovalDecisionKind.ACCEPT, 1, null, "review"));

        assertThat(events(runId, "OK")).doesNotContain("out#1");
    }

    @Test
    void stoppingTheRunWhileAnAgentWorksCancelsIt() {
        org.mockito.Mockito.doThrow(new CancellationException("stopped")).when(invoker).invoke(any(), any(), any(), any());
        var graph = GraphFixtures.graph().agent("a", A).edge("input", "a").build();

        String runId = run(graph);

        assertThat(orchestrator.get(runId).status()).isEqualTo("CANCELLED");
        assertThat(events(runId, "CANCELLED")).containsExactly("a#1");
    }

    @Test
    void aRunCancelledBeforeTheNextNodeEndsCancelled() {
        var invocations = new java.util.concurrent.atomic.AtomicReference<String>();
        org.mockito.Mockito.doAnswer(inv -> {
            invocations.set(((WorkflowAgentInvoker.Invocation) inv.getArgument(2)).runId());
            orchestrator.stop(invocations.get());
            var observer = (nl.metafactory.agents.workflow.agents.AgentRunObserver) inv.getArgument(3);
            assertThat(observer.stopRequested()).isTrue();
            observer.stopping("winding down");
            return "done";
        }).when(invoker).invoke(any(), any(), any(), any());
        var graph = GraphFixtures.graph().agent("a", A).agent("b", B).edge("input", "a").edge("a", "b").build();

        run(graph);

        assertThat(orchestrator.get(invocations.get()).status()).isEqualTo("CANCELLED");
        assertThat(events(invocations.get(), "STOPPING")).containsExactly("a#1");
    }

    @Test
    void anUnexpectedErrorFailsTheRunAndADefinitionReadFailureIsRecorded() {
        var failure = mock(DefinitionFileReadException.class);
        when(failure.relativeName()).thenReturn("workflows/wf.yaml");
        when(failure.sanitisedReason()).thenReturn("StreamReadException");
        when(orbs.runOrbsAnchoredTo(any(), eq(null))).thenThrow(failure);
        var graph = GraphFixtures.graph().agent("a", A).edge("input", "a").build();

        String runId = run(graph);

        assertThat(orchestrator.get(runId).status()).isEqualTo("FAILED");
        assertThat(orchestrator.get(runId).events()).anyMatch(e -> e.agentId().equals("workflow-definition"));
    }

    @Test
    void anUnexpectedRuntimeErrorFailsTheRun() {
        when(orbs.runOrbsAnchoredTo(any(), eq(null))).thenThrow(new IllegalStateException("boom"));
        var graph = GraphFixtures.graph().agent("a", A).edge("input", "a").build();

        assertThat(orchestrator.get(run(graph)).status()).isEqualTo("FAILED");
    }

    @Test
    void checkpointOutcomesAreRecordedOnTheNode() {
        when(checkpoints.afterAgent(any(), any(), any(), anyInt(), anyInt(), any())).thenReturn(Optional.of("pushed 1 file"));
        var graph = GraphFixtures.graph().agent("a", A).edge("input", "a").build();

        String runId = run(graph);

        assertThat(orchestrator.get(runId).events()).anyMatch(e -> e.agentId().equals("a#1") && e.title().equals("pushed 1 file"));
    }

    @Test
    void aNullAgentReplyIsTreatedAsEmpty() {
        org.mockito.Mockito.doReturn(null).when(invoker).invoke(any(), any(), any(), any());
        var graph = GraphFixtures.graph().agent("a", A).edge("input", "a").build();

        assertThat(orchestrator.get(run(graph)).status()).isEqualTo("COMPLETED");
    }

    @Test
    void theOrchestratorWithoutAGraphRunnerCannotRunAGraph() {
        var async = mock(AsyncPipelineRunner.class);
        var bare = new EmbabelOrchestrator(async, runStore, null, registry, orbs, mock(WorkflowTriggerCoordinator.class), invoker,
                new AgentWorkflowProperties(), new nl.metafactory.agents.orchestration.InMemoryAgentRunOutputs());
        var graph = GraphFixtures.graph().agent("a", A).edge("input", "a").build();
        var captured = ArgumentCaptor.forClass(Runnable.class);

        bare.start(request(graph));

        verify(async).run(captured.capture());
        assertThatThrownBy(() -> captured.getValue().run()).isInstanceOf(NullPointerException.class);
    }
}
