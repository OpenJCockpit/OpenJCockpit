package nl.metafactory.aicontrol.model;

import jakarta.validation.constraints.Size;

import java.util.UUID;

public record DiscoverySpecGenerationRequest(UUID specTemplateId, @Size(max = 200) String workflowId) {}
