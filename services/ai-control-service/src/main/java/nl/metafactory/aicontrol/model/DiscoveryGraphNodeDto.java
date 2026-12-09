package nl.metafactory.aicontrol.model;

import java.util.List;
import java.util.UUID;

public record DiscoveryGraphNodeDto(UUID id, String title, DiscoverySpecStatus status, List<UUID> dependsOn,
                                    boolean ready) {}
