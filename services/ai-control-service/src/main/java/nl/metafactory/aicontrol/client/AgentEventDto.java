package nl.metafactory.aicontrol.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * One run event. Graph runs also name the {@code nodeId} and {@code iteration} the event belongs to
 * ({@code agentId} is then the execution key, {@code nodeId#n}); chain runs leave both out.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AgentEventDto(Instant timestamp, String agentId, String title, String status, String evidenceRef,
                            String nodeId, Integer iteration) {

    public AgentEventDto(Instant timestamp, String agentId, String title, String status, String evidenceRef) {
        this(timestamp, agentId, title, status, evidenceRef, null, null);
    }
}
