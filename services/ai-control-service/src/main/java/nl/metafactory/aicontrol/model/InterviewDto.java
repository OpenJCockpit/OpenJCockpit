package nl.metafactory.aicontrol.model;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record InterviewDto(UUID id, UUID projectId, UUID templateId, InterviewKind kind, String title,
                           InterviewStatus status, List<InterviewAnswerDto> answers, int questionIndex, int followUps,
                           String currentQuestion, String assistantMessage, String createdBy, Instant createdAt,
                           Instant updatedAt) {}
