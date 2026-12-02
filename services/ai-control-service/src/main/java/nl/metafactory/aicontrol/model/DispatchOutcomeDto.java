package nl.metafactory.aicontrol.model;

import java.util.UUID;

public record DispatchOutcomeDto(UUID specId, DispatchResult result, UUID queueItemId, String message) {}
