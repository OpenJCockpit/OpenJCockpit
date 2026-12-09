package nl.metafactory.aicontrol.controltower.domain;

/** An answer as given: the question it answers (the template question or a follow-up) and the text. */
public record InterviewAnswer(String questionId, String question, String answer) {

    /** The question id of the answer that carries a feature interview's request. */
    public static final String FEATURE_REQUEST = "feature-request";
}
