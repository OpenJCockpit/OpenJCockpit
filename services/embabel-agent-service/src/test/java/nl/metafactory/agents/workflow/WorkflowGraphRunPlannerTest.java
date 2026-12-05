package nl.metafactory.agents.workflow;

import nl.metafactory.agents.approval.model.ApprovalGateConfig;
import nl.metafactory.agents.config.ApprovalGateProperties;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class WorkflowGraphRunPlannerTest {

    private static Map<String, Object> node(String id, String type, Map<String, Object> config) {
        return Map.of("id", id, "type", type, "config", config);
    }

    private static Map<String, Object> agent(String id, String ref) {
        return node(id, "agent", Map.of("agentRef", ref));
    }

    private static Map<String, Object> edge(String from, String port, String to) {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("node", from);
        if (port != null) {
            source.put("port", port);
        }
        return Map.of("id", "e-" + from + "-" + to + "-" + port, "source", source, "target", Map.of("node", to));
    }

    private static Map<String, Object> graph(List<Map<String, Object>> nodes, List<Map<String, Object>> edges) {
        return Map.of("schemaVersion", 2, "nodes", nodes, "edges", edges);
    }

    private static final Map<String, Object> INPUT = node("input", "input", Map.of());
    private static final Map<String, Object> OUTPUT = node("output", "output", Map.of());

    private static WorkflowGraphRunPlanner.RunPlan plan(List<Map<String, Object>> nodes, List<Map<String, Object>> edges) {
        return WorkflowGraphRunPlanner.plan(graph(nodes, edges));
    }

    @Test
    void aPlainChainYieldsAgentsInOrderAndNoGate() {
        var plan = plan(List.of(INPUT, agent("a", "local:one"), agent("b", "a2a:p:two"), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", "out", "b"), edge("b", null, "output")));

        assertThat(plan.executable()).isTrue();
        assertThat(plan.agentIds()).containsExactly("local:one", "a2a:p:two");
        assertThat(plan.approvalGate()).isNull();
    }

    @Test
    void anApprovalWithTheFeedbackLoopBecomesAGateOnTheReviewedAgent() {
        var plan = plan(List.of(INPUT, agent("a", "local:one"), node("ap", "approval", Map.of()), agent("b", "local:two"), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", null, "ap"), edge("ap", "changes", "a"),
                        edge("ap", "approved", "b"), edge("b", null, "output")));

        assertThat(plan.executable()).isTrue();
        assertThat(plan.agentIds()).containsExactly("local:one", "local:two");
        assertThat(plan.approvalGate()).isEqualTo(new ApprovalGateConfig(true, "local:one"));
    }

    @Test
    void anApprovalWithoutTheFeedbackEdgeIsStillAGate() {
        var plan = plan(List.of(INPUT, agent("a", "local:one"), node("ap", "approval", Map.of()), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", null, "ap"), edge("ap", "approved", "output")));

        assertThat(plan.approvalGate()).isEqualTo(new ApprovalGateConfig(true, "local:one"));
    }

    @Test
    void aNodeTypeTheRunnerCannotExecuteIsRefusedWithItsName() {
        var plan = plan(List.of(INPUT, agent("a", "local:one"), node("c", "condition", Map.of()), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", null, "c"), edge("c", null, "output")));

        assertThat(plan.executable()).isFalse();
        assertThat(plan.unsupportedReason()).contains("'c'").contains("condition");
    }

    @Test
    void aBranchingAgentIsRefused() {
        var plan = plan(List.of(INPUT, agent("a", "local:one"), agent("b", "local:two"), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", null, "b"), edge("a", null, "output"), edge("b", null, "output")));

        assertThat(plan.unsupportedReason()).contains("branches into 2 paths");
    }

    @Test
    void aCycleOtherThanTheFeedbackLoopIsRefused() {
        var plan = plan(List.of(INPUT, agent("a", "local:one"), agent("b", "local:two"), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", null, "b"), edge("b", null, "a")));

        assertThat(plan.unsupportedReason()).contains("cycle");
    }

    @Test
    void aConnectedRejectedPortIsRefused() {
        var plan = plan(List.of(INPUT, agent("a", "local:one"), node("ap", "approval", Map.of()), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", null, "ap"), edge("ap", "approved", "output"),
                        edge("ap", "rejected", "output")));

        assertThat(plan.unsupportedReason()).contains("rejected");
    }

    @Test
    void anApprovalThatLoopsBackToAnotherNodeIsRefused() {
        var plan = plan(List.of(INPUT, agent("a", "local:one"), agent("b", "local:two"), node("ap", "approval", Map.of()), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", null, "b"), edge("b", null, "ap"),
                        edge("ap", "changes", "a"), edge("ap", "approved", "output")));

        assertThat(plan.unsupportedReason()).contains("branches somewhere other than");
    }

    @Test
    void anApprovalWithTwoApprovedEdgesIsRefused() {
        var plan = plan(List.of(INPUT, agent("a", "local:one"), node("ap", "approval", Map.of()), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", null, "ap"), edge("ap", "approved", "output"),
                        edge("ap", "approved", "a")));

        assertThat(plan.unsupportedReason()).contains("branches somewhere other than");
    }

    @Test
    void anApprovalWithoutAnApprovedEdgeIsRefused() {
        var plan = plan(List.of(INPUT, agent("a", "local:one"), node("ap", "approval", Map.of()), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", null, "ap"), edge("ap", "changes", "a")));

        assertThat(plan.unsupportedReason()).contains("'approved' port").contains("not connected");
    }

    @Test
    void anApprovalBeforeAnyAgentIsRefused() {
        var plan = plan(List.of(INPUT, node("ap", "approval", Map.of()), agent("a", "local:one"), OUTPUT),
                List.of(edge("input", null, "ap"), edge("ap", "approved", "a"), edge("a", null, "output")));

        assertThat(plan.unsupportedReason()).contains("does not follow an agent");
    }

    @Test
    void aRepeatedAgentAndAnInvalidReferenceAreRefused() {
        var repeated = plan(List.of(INPUT, agent("a", "local:one"), agent("b", "local:one"), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", null, "b"), edge("b", null, "output")));
        var invalid = plan(List.of(INPUT, agent("a", "plain"), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", null, "output")));

        var noConfig = plan(List.of(INPUT, Map.of("id", "a", "type", "agent"), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", null, "output")));

        assertThat(noConfig.unsupportedReason()).contains("no catalog agent reference");
        assertThat(repeated.unsupportedReason()).contains("more than once");
        assertThat(invalid.unsupportedReason()).contains("no catalog agent reference");
    }

    @Test
    void structuralProblemsAreRefusedWithAReason() {
        var twoInputs = plan(List.of(INPUT, node("input2", "input", Map.of()), OUTPUT), List.of());
        var noInput = plan(List.of(agent("a", "local:one"), OUTPUT), List.of());
        var twoApprovals = plan(List.of(INPUT, node("p1", "approval", Map.of()), node("p2", "approval", Map.of()), OUTPUT), List.of());
        var noOutput = plan(List.of(INPUT, agent("a", "local:one")), List.of(edge("input", null, "a")));
        var danglingEnd = plan(List.of(INPUT, agent("a", "local:one"), OUTPUT), List.of(edge("input", null, "a")));
        var unknownTarget = plan(List.of(INPUT, OUTPUT), List.of(edge("input", null, "ghost")));
        var outputWithEdges = plan(List.of(INPUT, agent("a", "local:one"), OUTPUT),
                List.of(edge("input", null, "output"), edge("output", null, "a")));
        var orphan = plan(List.of(INPUT, agent("a", "local:one"), agent("lonely", "local:two"), OUTPUT),
                List.of(edge("input", null, "a"), edge("a", null, "output")));
        var noAgents = plan(List.of(INPUT, OUTPUT), List.of(edge("input", null, "output")));

        assertThat(twoInputs.unsupportedReason()).contains("more than one input");
        assertThat(noInput.unsupportedReason()).contains("no input node");
        assertThat(twoApprovals.unsupportedReason()).contains("more than one approval");
        assertThat(noOutput.unsupportedReason()).contains("exactly one output");
        assertThat(danglingEnd.unsupportedReason()).contains("does not lead to the output");
        assertThat(unknownTarget.unsupportedReason()).contains("unknown node 'ghost'");
        assertThat(outputWithEdges.unsupportedReason()).contains("has outgoing edges");
        assertThat(orphan.unsupportedReason()).contains("not on the single path");
        assertThat(noAgents.unsupportedReason()).isEqualTo(WorkflowGraphRunPlanner.NO_AGENTS);
    }

    @Test
    void aMissingOrEmptyGraphIsRefused() {
        assertThat(WorkflowGraphRunPlanner.plan(null).executable()).isFalse();
        assertThat(WorkflowGraphRunPlanner.plan(Map.of()).unsupportedReason()).contains("no input node");
    }

    /** P3.2: a converted workflow must run exactly as its linear form did, gate first, middle, last and absent. */
    @Test
    void everyConvertedLinearShapeYieldsTheSameAgentsAndGateAsTheLinearFields() {
        var converter = new WorkflowGraphConverter(new ApprovalGateProperties());
        List<String> agents = List.of("local:requirement", "a2a:p:realisation", "local:evidence");
        List<ApprovalGateConfig> gates = new ArrayList<>();
        gates.add(null);
        gates.add(new ApprovalGateConfig(false, "local:requirement"));
        agents.forEach(a -> gates.add(new ApprovalGateConfig(true, a)));

        for (ApprovalGateConfig gate : gates) {
            var linear = new WorkflowDefinition("wf", "Name", "P", null, "d", agents, List.of(), List.of(), List.of(),
                    null, null, true, null, "ACTIVE", null, null, gate, null);
            var plan = WorkflowGraphRunPlanner.plan(converter.fromLinear(linear).graph());

            assertThat(plan.executable()).as("gate %s", gate).isTrue();
            assertThat(plan.agentIds()).as("agents for %s", gate).isEqualTo(agents);
            assertThat(plan.approvalGate()).as("gate for %s", gate)
                    .isEqualTo(gate != null && gate.enabled() ? gate : null);
        }
    }
}
