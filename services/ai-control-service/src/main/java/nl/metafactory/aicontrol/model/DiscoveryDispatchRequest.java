package nl.metafactory.aicontrol.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record DiscoveryDispatchRequest(@NotBlank @Size(max = 200) String workflowId) {}
