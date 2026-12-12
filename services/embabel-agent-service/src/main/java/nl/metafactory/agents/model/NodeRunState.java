package nl.metafactory.agents.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Run-time state of one graph node, derived from the run's events: the newest event of a node gives its status,
 * the highest execution key its iteration. A node without events is not listed (clients treat it as pending).
 */
public record NodeRunState(String status, int iteration) {

    /** Null when no event belongs to a graph node, i.e. for a chain run. */
    public static Map<String, NodeRunState> fromEvents(List<AgentEvent> events) {
        Map<String, NodeRunState> states = new LinkedHashMap<>();
        for (AgentEvent event : events) {
            if (event.nodeId() == null) {
                continue;
            }
            String status = switch (event.status()) {
                case "RUNNING", "STOPPING" -> "RUNNING";
                case "AWAITING_APPROVAL" -> "AWAITING_APPROVAL";
                case "FAILED", "CANCELLED" -> "FAILED";
                case "SKIPPED" -> "SKIPPED";
                default -> "OK";
            };
            NodeRunState previous = states.get(event.nodeId());
            int iteration = SKIPPED.equals(status) ? (previous == null ? 0 : previous.iteration())
                    : Math.max(event.iteration(), previous == null ? 0 : previous.iteration());
            states.put(event.nodeId(), new NodeRunState(status, iteration));
        }
        return states.isEmpty() ? null : states;
    }

    private static final String SKIPPED = "SKIPPED";
}
