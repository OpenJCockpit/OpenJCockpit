package nl.metafactory.aicontrol.model;

import java.util.List;
import java.util.UUID;

public record InterviewTemplateDto(UUID id, String name, InterviewKind kind, List<InterviewQuestionDto> questions,
                                   boolean builtIn) {}
