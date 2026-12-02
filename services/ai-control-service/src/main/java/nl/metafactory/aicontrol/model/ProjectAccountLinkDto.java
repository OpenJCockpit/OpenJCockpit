package nl.metafactory.aicontrol.model;

import java.time.Instant;

public record ProjectAccountLinkDto(String accountId, String displayName, String assignedBy, Instant assignedAt) {}
