package nl.metafactory.agents.model;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One event of a run. For a graph run {@code agentId} carries the node execution key ({@code nodeId#n}); the
 * event then also names its {@code nodeId} and {@code iteration} (derived from the key, so history stored before
 * these fields existed reads the same) and clients group by node without parsing the key. Chain runs have neither.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AgentEvent(
        Instant timestamp,
        String agentId,
        String title,
        String status,
        String evidenceRef,
        String nodeId,
        Integer iteration
) {
    private static final Pattern EXECUTION_KEY = Pattern.compile("^([a-z][a-z0-9_]*)#(\\d+)$");

    public AgentEvent {
        if (nodeId == null && agentId != null) {
            Matcher key = EXECUTION_KEY.matcher(agentId);
            if (key.matches()) {
                nodeId = key.group(1);
                iteration = Integer.valueOf(key.group(2));
            }
        }
    }

    public AgentEvent(Instant timestamp, String agentId, String title, String status, String evidenceRef) {
        this(timestamp, agentId, title, status, evidenceRef, null, null);
    }
}
