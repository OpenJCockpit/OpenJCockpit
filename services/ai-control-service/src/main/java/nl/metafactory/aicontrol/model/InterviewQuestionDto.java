package nl.metafactory.aicontrol.model;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** One question of an interview template; {@code completionCriteria} tells the assistant when an answer suffices. */
public record InterviewQuestionDto(
        @NotBlank @Size(max = 80) String id,
        @NotBlank @Size(max = 1000) String text,
        boolean required,
        @Min(0) @Max(5) int maxFollowUps,
        @Size(max = 1000) String completionCriteria
) {}
