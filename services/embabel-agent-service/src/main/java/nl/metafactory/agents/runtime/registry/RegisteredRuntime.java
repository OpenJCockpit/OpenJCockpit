package nl.metafactory.agents.runtime.registry;

import java.time.Instant;

/** A runtime that reported itself. {@code lastHeartbeatAt} is the last time it was known to be up. */
public record RegisteredRuntime(String id, String name, String baseUrl, Status status, Instant registeredAt,
                                Instant lastHeartbeatAt) {

    public enum Status { UP, DOWN }
}
