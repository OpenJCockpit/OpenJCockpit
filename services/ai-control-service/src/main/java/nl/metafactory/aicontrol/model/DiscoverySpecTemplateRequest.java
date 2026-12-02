package nl.metafactory.aicontrol.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record DiscoverySpecTemplateRequest(
        @NotBlank @Size(max = 160) String name,
        @NotBlank @Size(max = 20000) String content
) {}
