package nl.metafactory.agents.workflow;

import nl.metafactory.agents.approval.model.ApprovalGateConfig;
import nl.metafactory.agents.config.ApprovalGateProperties;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import nl.metafactory.agents.workflow.model.WorkflowGraphStatus;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class WorkflowGraphConverterTest {

    private final WorkflowGraphConverter converter = new WorkflowGraphConverter(new ApprovalGateProperties());

    private static WorkflowDefinition workflow(List<String> agents, ApprovalGateConfig gate, boolean promptRequired) {
        return new WorkflowDefinition("wf-1", "Flow", null, "wg-1", "desc", agents, List.of(), List.of(), List.of(),
                null, null, promptRequired, null, "ACTIVE", null, null, gate, null);
    }

    @SuppressWarnings("unchecked")
    private static List<String> edgeIds(Map<String, Object> graph) {
        return ((List<Map<String, Object>>) graph.get("edges")).stream().map(e -> (String) e.get("id")).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<String> nodeIds(Map<String, Object> graph) {
        return ((List<Map<String, Object>>) graph.get("nodes")).stream().map(n -> (String) n.get("id")).toList();
    }

    @Test
    void chainWithoutGateIsInputAgentsOutput() {
        var result = converter.fromLinear(workflow(List.of("local:a", "local:b"), null, true));

        assertThat(result.warnings()).isEmpty();
        assertThat(result.status()).isEqualTo(WorkflowGraphStatus.CONVERTED);
        assertThat(nodeIds(result.graph())).containsExactly("input", "agent_1", "agent_2", "output");
        assertThat(edgeIds(result.graph())).containsExactly("e-input-agent_1", "e-agent_1-agent_2", "e-agent_2-output");
        assertThat(result.graph()).containsEntry("schemaVersion", 2).containsEntry("id", "wf-1");
    }

    @Test
    void gateInTheMiddleAddsApprovalWithFeedbackLoop() {
        var result = converter.fromLinear(workflow(List.of("local:a", "local:b", "local:c"),
                new ApprovalGateConfig(true, "local:b"), false));

        assertThat(nodeIds(result.graph())).containsExactly("input", "agent_1", "agent_2", "approval", "agent_3", "output");
        assertThat(edgeIds(result.graph())).containsExactly("e-input-agent_1", "e-agent_1-agent_2", "e-agent_2-approval",
                "e-approval-agent_2-changes", "e-approval-agent_3-approved", "e-agent_3-output");
    }

    @Test
    void gateOnFirstAndLastAgent() {
        var first = converter.fromLinear(workflow(List.of("local:a", "local:b"), new ApprovalGateConfig(true, "local:a"), false));
        var last = converter.fromLinear(workflow(List.of("local:a", "local:b"), new ApprovalGateConfig(true, "local:b"), false));

        assertThat(nodeIds(first.graph())).containsExactly("input", "agent_1", "approval", "agent_2", "output");
        assertThat(nodeIds(last.graph())).containsExactly("input", "agent_1", "agent_2", "approval", "output");
        assertThat(edgeIds(last.graph())).contains("e-approval-output-approved");
    }

    @Test
    void disabledGateAddsNoApproval() {
        var result = converter.fromLinear(workflow(List.of("local:a"), new ApprovalGateConfig(false, "local:a"), false));

        assertThat(nodeIds(result.graph())).doesNotContain("approval");
    }

    @Test
    void gateStageNotAmongAgentsIsAWarning() {
        var result = converter.fromLinear(workflow(List.of("local:a"), new ApprovalGateConfig(true, "local:zzz"), false));

        assertThat(result.status()).isEqualTo(WorkflowGraphStatus.NEEDS_ATTENTION);
        assertThat(result.warnings()).singleElement().asString().contains("local:zzz");
        assertThat(nodeIds(result.graph())).doesNotContain("approval");
    }

    @Test
    void noAgentsAndNonRefAgentsAreWarnings() {
        var none = converter.fromLinear(workflow(List.of(), null, false));
        var legacy = converter.fromLinear(workflow(List.of("requirement", "local:a"), null, false));

        assertThat(none.status()).isEqualTo(WorkflowGraphStatus.NEEDS_ATTENTION);
        assertThat(nodeIds(none.graph())).containsExactly("input", "output");
        assertThat(legacy.warnings()).singleElement().asString().contains("requirement");
        assertThat(nodeIds(legacy.graph())).containsExactly("input", "agent_1", "output");
    }

    @Test
    void repeatedAgentIsWarnedButKeptAsSeparateNodes() {
        var result = converter.fromLinear(workflow(List.of("local:a", "local:a"), null, false));

        assertThat(result.warnings()).singleElement().asString().contains("more than once");
        assertThat(nodeIds(result.graph())).containsExactly("input", "agent_1", "agent_2", "output");
    }

    @Test
    void convertIsIdempotentAndKeepsLinearFields() {
        var definition = workflow(List.of("local:a"), null, false);

        var once = converter.convert(definition);
        var twice = converter.convert(once);

        assertThat(once.agentIds()).containsExactly("local:a");
        assertThat(once.graphStatus()).isEqualTo(WorkflowGraphStatus.CONVERTED);
        assertThat(twice).isSameAs(once);
    }

    @Test
    void blankNameFallsBackAndDescriptionIsOmittedWhenBlank() {
        var definition = new WorkflowDefinition("wf-1", " ", null, "wg-1", " ", List.of("local:a"), List.of(), List.of(),
                List.of(), null, null, false, null, "ACTIVE", null, null, null, null);

        var graph = converter.fromLinear(definition).graph();

        assertThat(graph).containsEntry("name", "Workflow").doesNotContainKey("description");
    }
}
