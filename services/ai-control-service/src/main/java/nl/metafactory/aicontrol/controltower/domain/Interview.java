package nl.metafactory.aicontrol.controltower.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import nl.metafactory.aicontrol.model.InterviewKind;
import nl.metafactory.aicontrol.model.InterviewStatus;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A project or feature discovery interview. It walks through its template's questions; the assistant may ask a
 * bounded number of follow-ups per question. Assessment and generation may run asynchronously (an agent run):
 * the interview then waits in {@link InterviewStatus#ASSESSING} or {@link InterviewStatus#GENERATING}.
 */
@Entity
@Table(name = "discovery_interviews")
public class Interview {

    static final int MAX_TITLE = 140;
    static final int MAX_MESSAGE = 1000;
    static final String DEFAULT_FOLLOW_UP = "Can you give a concrete example?";

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "project_id", nullable = false, updatable = false)
    private UUID projectId;

    @Column(name = "template_id", nullable = false, updatable = false)
    private UUID templateId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private InterviewKind kind;

    @Column(nullable = false, length = 300, updatable = false)
    private String title;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private InterviewStatus status;

    @Column(name = "answers_json", nullable = false, columnDefinition = "TEXT")
    private String answersJson;

    @Column(name = "question_index", nullable = false)
    private int questionIndex;

    @Column(name = "follow_ups", nullable = false)
    private int followUps;

    @Column(name = "current_question", nullable = false, columnDefinition = "TEXT")
    private String currentQuestion;

    @Column(name = "assistant_run_id", length = 200)
    private String assistantRunId;

    @Column(name = "assistant_message", length = MAX_MESSAGE)
    private String assistantMessage;

    @Column(name = "generation_template_id")
    private UUID generationTemplateId;

    @Column(name = "generation_workflow_id", length = 200)
    private String generationWorkflowId;

    @Column(name = "created_by", length = 255, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private Long version;

    protected Interview() {
    }

    /**
     * @param featureRequest null or blank for a project interview; otherwise recorded as the first answer
     */
    public Interview(UUID projectId, InterviewTemplate template, String featureRequest, String createdBy,
                     Instant at) {
        List<InterviewQuestion> questions = template.getQuestions();
        if (questions.isEmpty()) {
            throw new IllegalArgumentException("Template must contain questions");
        }
        boolean feature = featureRequest != null && !featureRequest.isBlank();
        this.id = UUID.randomUUID();
        this.projectId = projectId;
        this.templateId = template.getId();
        this.kind = template.getKind();
        this.title = feature ? truncate(featureRequest.strip(), MAX_TITLE) : "Project discovery";
        this.status = InterviewStatus.ACTIVE;
        this.answersJson = DiscoveryJson.write(feature
                ? List.of(new InterviewAnswer(InterviewAnswer.FEATURE_REQUEST, "New feature request",
                featureRequest.strip()))
                : List.of());
        this.questionIndex = 0;
        this.followUps = 0;
        this.currentQuestion = questions.getFirst().text();
        this.createdBy = createdBy;
        this.createdAt = at;
        this.updatedAt = at;
    }

    /** Records the answer to the current question; the caller then assesses it. */
    public InterviewQuestion recordAnswer(List<InterviewQuestion> questions, String answer, Instant at) {
        requireStatus(InterviewStatus.ACTIVE);
        InterviewQuestion question = questions.get(questionIndex);
        List<InterviewAnswer> history = new ArrayList<>(getAnswers());
        history.add(new InterviewAnswer(question.id(), currentQuestion, answer.strip()));
        this.answersJson = DiscoveryJson.write(history);
        this.assistantMessage = null;
        this.updatedAt = at;
        return question;
    }

    /** The assessment of the last answer runs asynchronously as {@code runId}. */
    public void awaitAssessment(String runId, Instant at) {
        requireStatus(InterviewStatus.ACTIVE);
        this.status = InterviewStatus.ASSESSING;
        this.assistantRunId = runId;
        this.updatedAt = at;
    }

    /**
     * Applies the assessment of the last answer: asks a follow-up while the answer is inadequate and the
     * question's follow-up budget lasts, otherwise moves on to the next question or completes the interview.
     */
    public void applyAssessment(List<InterviewQuestion> questions, boolean adequate, String followUpQuestion,
                                Instant at) {
        requireStatus(InterviewStatus.ACTIVE, InterviewStatus.ASSESSING);
        InterviewQuestion question = questions.get(questionIndex);
        boolean askMore = !adequate && followUps < Math.max(0, question.maxFollowUps());
        int next = askMore ? questionIndex : questionIndex + 1;
        boolean complete = next >= questions.size();
        this.questionIndex = next;
        this.followUps = askMore ? followUps + 1 : 0;
        this.status = complete ? InterviewStatus.COMPLETE : InterviewStatus.ACTIVE;
        if (askMore) {
            this.currentQuestion = followUpQuestion == null || followUpQuestion.isBlank()
                    ? DEFAULT_FOLLOW_UP : followUpQuestion.strip();
        } else {
            this.currentQuestion = complete ? "" : questions.get(next).text();
        }
        this.assistantRunId = null;
        this.assistantMessage = null;
        this.updatedAt = at;
    }

    /** The assessment failed: the last answer is withdrawn so it can be given again. */
    public void rejectAssessment(String message, Instant at) {
        requireStatus(InterviewStatus.ASSESSING);
        List<InterviewAnswer> history = new ArrayList<>(getAnswers());
        history.removeLast();
        this.answersJson = DiscoveryJson.write(history);
        this.status = InterviewStatus.ACTIVE;
        this.assistantRunId = null;
        this.assistantMessage = truncate(message, MAX_MESSAGE);
        this.updatedAt = at;
    }

    /** Spec generation runs asynchronously as {@code runId}, with the given spec template and workflow. */
    public void awaitGeneration(String runId, UUID specTemplateId, String workflowId, Instant at) {
        requireStatus(InterviewStatus.COMPLETE);
        this.status = InterviewStatus.GENERATING;
        this.assistantRunId = runId;
        this.generationTemplateId = specTemplateId;
        this.generationWorkflowId = workflowId;
        this.assistantMessage = null;
        this.updatedAt = at;
    }

    public void markGenerated(Instant at) {
        requireStatus(InterviewStatus.COMPLETE, InterviewStatus.GENERATING);
        this.status = InterviewStatus.GENERATED;
        this.assistantRunId = null;
        this.assistantMessage = null;
        this.updatedAt = at;
    }

    /** Generation failed: the interview is COMPLETE again, so generation can be retried. */
    public void generationFailed(String message, Instant at) {
        requireStatus(InterviewStatus.COMPLETE, InterviewStatus.GENERATING);
        this.status = InterviewStatus.COMPLETE;
        this.assistantRunId = null;
        this.assistantMessage = truncate(message, MAX_MESSAGE);
        this.updatedAt = at;
    }

    /** Whether this project interview may serve as the context for feature interviews. */
    public boolean isFinishedProjectInterview() {
        return kind == InterviewKind.PROJECT
                && (status == InterviewStatus.COMPLETE || status == InterviewStatus.GENERATED);
    }

    private void requireStatus(InterviewStatus... allowed) {
        for (InterviewStatus candidate : allowed) {
            if (status == candidate) {
                return;
            }
        }
        throw new IllegalStateException("Interview is " + status);
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    public UUID getId() { return id; }
    public UUID getProjectId() { return projectId; }
    public UUID getTemplateId() { return templateId; }
    public InterviewKind getKind() { return kind; }
    public String getTitle() { return title; }
    public InterviewStatus getStatus() { return status; }
    public List<InterviewAnswer> getAnswers() { return DiscoveryJson.answers(answersJson); }
    public int getQuestionIndex() { return questionIndex; }
    public int getFollowUps() { return followUps; }
    public String getCurrentQuestion() { return currentQuestion; }
    public String getAssistantRunId() { return assistantRunId; }
    public String getAssistantMessage() { return assistantMessage; }
    public UUID getGenerationTemplateId() { return generationTemplateId; }
    public String getGenerationWorkflowId() { return generationWorkflowId; }
    public String getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
