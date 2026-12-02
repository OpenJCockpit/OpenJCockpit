package nl.metafactory.aicontrol.controltower.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import nl.metafactory.aicontrol.model.InterviewKind;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A reusable question set for a project or feature interview. Built-in templates are seeded and read-only. */
@Entity
@Table(name = "discovery_interview_templates")
public class InterviewTemplate {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, length = 160)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private InterviewKind kind;

    @Column(name = "questions_json", nullable = false, columnDefinition = "TEXT")
    private String questionsJson;

    @Column(name = "built_in", nullable = false, updatable = false)
    private boolean builtIn;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected InterviewTemplate() {
    }

    public InterviewTemplate(String name, InterviewKind kind, List<InterviewQuestion> questions, boolean builtIn,
                             Instant at) {
        this.id = UUID.randomUUID();
        this.builtIn = builtIn;
        this.createdAt = at;
        replace(name, kind, questions, at);
    }

    public void replace(String newName, InterviewKind newKind, List<InterviewQuestion> newQuestions, Instant at) {
        this.name = newName;
        this.kind = newKind;
        this.questionsJson = DiscoveryJson.write(newQuestions);
        this.updatedAt = at;
    }

    public UUID getId() { return id; }
    public String getName() { return name; }
    public InterviewKind getKind() { return kind; }
    public List<InterviewQuestion> getQuestions() { return DiscoveryJson.questions(questionsJson); }
    public boolean isBuiltIn() { return builtIn; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
