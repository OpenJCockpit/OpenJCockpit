package nl.metafactory.aicontrol.model;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record InterviewStartRequest(@NotNull UUID templateId, @Size(max = 4000) String featureRequest) {}
