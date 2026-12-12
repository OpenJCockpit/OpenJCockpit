package nl.metafactory.agents.workflow;

import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import nl.metafactory.agents.workflow.model.WorkflowOrb;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Re-anchors workflow orbs from an agent reference to a graph node id (graph-execution spec section 8). An orb whose
 * {@code placementStage} matches the {@code agentRef} of exactly one agent node gets that node as
 * {@code placementNodeId}; with several matching nodes it stays unanchored and is reported, so the designer can show
 * the workflow as needing attention (start is not blocked; the orb is skipped at run time). Pure, no I/O.
 */
public final class WorkflowOrbAnchors {

    private WorkflowOrbAnchors() {
    }

    /** The definition with its orbs re-anchored, and how many orbs could not be (ambiguous anchor). */
    public record Result(WorkflowDefinition definition, int ambiguous) {
    }

    public static Result reanchor(WorkflowDefinition definition) {
        List<WorkflowOrb> orbs = definition.workflowOrbs();
        if (orbs == null || orbs.isEmpty() || !WorkflowGraphConverter.hasGraph(definition)) {
            return new Result(definition, 0);
        }
        int ambiguous = 0;
        List<WorkflowOrb> out = new ArrayList<>();
        for (WorkflowOrb orb : orbs) {
            String stage = orb.placementStage();
            if (stage == null || stage.isBlank() || orb.placementNodeId() != null) {
                out.add(orb);
                continue;
            }
            List<String> nodes = agentNodesFor(definition.graph(), stage);
            if (nodes.size() == 1) {
                out.add(new WorkflowOrb(orb.workflowId(), orb.mode(), stage, nodes.get(0)));
            } else {
                out.add(orb);
                ambiguous += nodes.size() > 1 ? 1 : 0;
            }
        }
        return new Result(definition.withWorkflowOrbs(out), ambiguous);
    }

    private static List<String> agentNodesFor(Map<String, Object> graph, String agentRef) {
        List<String> ids = new ArrayList<>();
        if (graph.get("nodes") instanceof Iterable<?> nodes) {
            for (Object item : nodes) {
                if (item instanceof Map<?, ?> node && "agent".equals(node.get("type"))
                        && node.get("config") instanceof Map<?, ?> config && agentRef.equals(config.get("agentRef"))) {
                    ids.add(String.valueOf(node.get("id")));
                }
            }
        }
        return ids;
    }
}
