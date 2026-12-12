package nl.metafactory.aicontrol.service;

import java.util.Collection;
import java.util.Map;

/** Reads the agent nodes of a workflow graph document (the opaque node-and-edge JSON). */
final class WorkflowGraphAgents {

    private WorkflowGraphAgents() {
    }

    /** True when the graph has at least one node of type {@code agent}. */
    static boolean hasAgentNode(Map<String, Object> graph) {
        return graph != null && graph.get("nodes") instanceof Collection<?> nodes
                && nodes.stream().anyMatch(n -> n instanceof Map<?, ?> m && "agent".equals(m.get("type")));
    }
}
