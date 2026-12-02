package nl.metafactory.aicontrol.model;

import java.util.List;
import java.util.UUID;

public record DiscoveryGraphDto(List<DiscoveryGraphNodeDto> nodes, List<UUID> topologicalOrder) {}
