package nl.metafactory.aicontrol.controltower.domain;

/** One interview question; {@code completionCriteria} tells the assistant when an answer is adequate. */
public record InterviewQuestion(String id, String text, boolean required, int maxFollowUps,
                                String completionCriteria) {
}
