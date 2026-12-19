package nl.metafactory.aicontrol.client;

import java.time.Instant;

/** A registered agent runtime as relayed from embabel-agent-service. */
public record AgentRuntimeDto(String id, String name, String status, Instant registeredAt, Instant lastHeartbeatAt) {
}
