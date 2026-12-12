package nl.metafactory.agents.model;

import java.util.Map;

/**
 * Marks a run request as a graph run (graph-execution spec section 5): the graph document the run executes
 * (embedded, so it never re-reads the workflow definition) and the trigger source the per-node policy checks use.
 */
public record GraphRunSpec(Map<String, Object> document, String triggerSource) {
}
