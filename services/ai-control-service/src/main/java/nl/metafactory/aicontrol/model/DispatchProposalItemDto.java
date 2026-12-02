package nl.metafactory.aicontrol.model;

import java.util.UUID;

public record DispatchProposalItemDto(UUID specId, String title, String specFile, int priority, String reason) {}
