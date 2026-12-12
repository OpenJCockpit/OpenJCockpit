package nl.metafactory.agents.workflow;

import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import nl.metafactory.agents.workflow.model.WorkflowOrb;
import nl.metafactory.agents.workflow.model.WorkflowOrbMode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class WorkflowOrbAnchorsTest {

    private static Map<String, Object> graph(String... agentRefs) {
        var nodes = new java.util.ArrayList<Map<String, Object>>();
        nodes.add(Map.of("id", "input", "type", "input", "config", Map.of()));
        for (int i = 0; i < agentRefs.length; i++) {
            nodes.add(Map.of("id", "agent_" + (i + 1), "type", "agent", "config", Map.of("agentRef", agentRefs[i])));
        }
        return Map.of("nodes", nodes, "edges", List.of());
    }

    private static WorkflowDefinition workflow(Map<String, Object> graph, WorkflowOrb... orbs) {
        return new WorkflowDefinition("wf", "n", null, null, null, List.of(), List.of(), List.of(), List.of(), null, null, false,
                null, "ACTIVE", null, null, null, List.of(orbs), graph, null);
    }

    @Test
    void anOrbWhoseAgentIsOnOneNodeIsAnchoredToThatNode() {
        var orb = new WorkflowOrb("child", WorkflowOrbMode.PARALLEL, "local:b");
        var result = WorkflowOrbAnchors.reanchor(workflow(graph("local:a", "local:b"), orb));

        assertThat(result.ambiguous()).isZero();
        assertThat(result.definition().workflowOrbs().get(0).placementNodeId()).isEqualTo("agent_2");
        assertThat(result.definition().workflowOrbs().get(0).placementStage()).isEqualTo("local:b");
    }

    @Test
    void anOrbWhoseAgentIsOnSeveralNodesIsReportedAndLeftUnanchored() {
        var orb = new WorkflowOrb("child", WorkflowOrbMode.SEQUENTIAL, "local:a");
        var result = WorkflowOrbAnchors.reanchor(workflow(graph("local:a", "local:a"), orb));

        assertThat(result.ambiguous()).isEqualTo(1);
        assertThat(result.definition().workflowOrbs().get(0).placementNodeId()).isNull();
    }

    @Test
    void otherOrbsAndWorkflowsAreLeftAlone() {
        var first = new WorkflowOrb("c1", WorkflowOrbMode.PARALLEL, null);
        var blank = new WorkflowOrb("c2", WorkflowOrbMode.PARALLEL, " ");
        var anchored = new WorkflowOrb("c3", WorkflowOrbMode.PARALLEL, "local:a", "agent_1");
        var unknown = new WorkflowOrb("c4", WorkflowOrbMode.PARALLEL, "local:zzz");
        var definition = workflow(graph("local:a"), first, blank, anchored, unknown);

        var result = WorkflowOrbAnchors.reanchor(definition);

        assertThat(result.definition().workflowOrbs()).containsExactly(first, blank, anchored, unknown);
        assertThat(result.ambiguous()).isZero();
        var noGraph = workflow(null, first);
        assertThat(WorkflowOrbAnchors.reanchor(noGraph).definition()).isSameAs(noGraph);
        var noOrbs = workflow(graph("local:a"));
        assertThat(WorkflowOrbAnchors.reanchor(noOrbs).definition()).isSameAs(noOrbs);
        var nullOrbs = new WorkflowDefinition("wf", "n", null, null, null, List.of(), List.of(), List.of(), List.of(), null, null, false,
                null, "ACTIVE", null, null, null, null, graph("local:a"), null);
        assertThat(WorkflowOrbAnchors.reanchor(nullOrbs).definition()).isSameAs(nullOrbs);
    }
}
