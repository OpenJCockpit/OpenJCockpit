package nl.metafactory.aicontrol.model;

import java.util.UUID;

public record DiscoverySpecTemplateDto(UUID id, String name, String content, boolean defaultTemplate,
                                       boolean builtIn) {}
