package nl.metafactory.aicontrol.model;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record DiscoverySpecDto(UUID id, UUID projectId, UUID interviewId, int ordinal, String title, String slug,
                               DiscoverySpecStatus status, String body, List<UUID> dependsOn, String specFile,
                               String branch, String commitHash, String pullRequestUrl, UUID queueItemId,
                               String createdBy, String approvedBy, Instant approvedAt, String dispatchedBy,
                               Instant dispatchedAt, Instant createdAt) {}
