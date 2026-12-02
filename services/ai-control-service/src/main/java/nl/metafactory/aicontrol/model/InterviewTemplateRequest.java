package nl.metafactory.aicontrol.model;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

public record InterviewTemplateRequest(
        @NotBlank @Size(max = 160) String name,
        @NotNull InterviewKind kind,
        @NotNull @Size(min = 1, max = 30) List<@Valid @NotNull InterviewQuestionDto> questions
) {}
