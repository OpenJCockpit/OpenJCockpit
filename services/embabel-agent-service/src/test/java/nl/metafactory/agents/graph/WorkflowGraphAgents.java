package nl.metafactory.agents.graph;

import nl.metafactory.agents.workflow.WorkflowGraphRunPlanner;

import java.util.List;
import java.util.Map;

/** Test helper: the agent references of a graph document. */
final class WorkflowGraphAgents {

    private WorkflowGraphAgents() {
    }

    static List<String> refs(Map<String, Object> graph) {
        return WorkflowGraphRunPlanner.agentRefs(graph);
    }
}
