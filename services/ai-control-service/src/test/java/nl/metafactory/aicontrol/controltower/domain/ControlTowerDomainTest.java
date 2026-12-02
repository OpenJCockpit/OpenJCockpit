package nl.metafactory.aicontrol.controltower.domain;

import nl.metafactory.aicontrol.model.DiscoverySpecStatus;
import nl.metafactory.aicontrol.model.InterviewKind;
import nl.metafactory.aicontrol.model.InterviewStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ControlTowerDomainTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant T1 = T0.plusSeconds(60);
    private static final UUID PROJECT = UUID.randomUUID();

    private static final List<InterviewQuestion> QUESTIONS = List.of(
            new InterviewQuestion("goal", "Goal?", true, 1, "measurable"),
            new InterviewQuestion("scope", "Scope?", true, 0, null));

    private static InterviewTemplate template(InterviewKind kind) {
        return new InterviewTemplate("Discovery", kind, QUESTIONS, false, T0);
    }

    // ── InterviewTemplate and DiscoverySpecTemplate ────────────────────────────

    @Test
    void templateKeepsItsQuestionsAndCanBeReplaced() {
        InterviewTemplate template = new InterviewTemplate("Project", InterviewKind.PROJECT, QUESTIONS, true, T0);
        assertThat(template.getId()).isNotNull();
        assertThat(template.getQuestions()).isEqualTo(QUESTIONS);
        assertThat(template.isBuiltIn()).isTrue();
        assertThat(template.getCreatedAt()).isEqualTo(T0);

        template.replace("Feature", InterviewKind.FEATURE, QUESTIONS.subList(0, 1), T1);

        assertThat(template.getName()).isEqualTo("Feature");
        assertThat(template.getKind()).isEqualTo(InterviewKind.FEATURE);
        assertThat(template.getQuestions()).hasSize(1);
        assertThat(template.getUpdatedAt()).isEqualTo(T1);
    }

    @Test
    void specTemplateKeepsItsValues() {
        DiscoverySpecTemplate template = new DiscoverySpecTemplate("Default", "{{SPEC_ID}}", true, false, T0);
        assertThat(template.getId()).isNotNull();
        assertThat(template.getName()).isEqualTo("Default");
        assertThat(template.getContent()).isEqualTo("{{SPEC_ID}}");
        assertThat(template.isDefaultTemplate()).isTrue();
        assertThat(template.isBuiltIn()).isFalse();
        assertThat(template.getCreatedAt()).isEqualTo(T0);
    }

    @Test
    void unreadableJsonIsReportedAsCorruptState() {
        assertThatThrownBy(() -> DiscoveryJson.questions("not json")).isInstanceOf(IllegalStateException.class);
    }

    // ── Interview ──────────────────────────────────────────────────────────────

    @Test
    void projectInterviewStartsAtTheFirstQuestion() {
        InterviewTemplate template = template(InterviewKind.PROJECT);
        Interview interview = new Interview(PROJECT, template, "  ", "alice", T0);

        assertThat(interview.getId()).isNotNull();
        assertThat(interview.getProjectId()).isEqualTo(PROJECT);
        assertThat(interview.getTemplateId()).isEqualTo(template.getId());
        assertThat(interview.getKind()).isEqualTo(InterviewKind.PROJECT);
        assertThat(interview.getTitle()).isEqualTo("Project discovery");
        assertThat(interview.getStatus()).isEqualTo(InterviewStatus.ACTIVE);
        assertThat(interview.getAnswers()).isEmpty();
        assertThat(interview.getCurrentQuestion()).isEqualTo("Goal?");
        assertThat(interview.getCreatedBy()).isEqualTo("alice");
        assertThat(interview.getCreatedAt()).isEqualTo(T0);
        assertThat(interview.getUpdatedAt()).isEqualTo(T0);
        assertThat(interview.isFinishedProjectInterview()).isFalse();
    }

    @Test
    void featureInterviewRecordsTheRequestAndAShortTitle() {
        String request = "x".repeat(200);
        Interview interview = new Interview(PROJECT, template(InterviewKind.FEATURE), request, "alice", T0);

        assertThat(interview.getTitle()).hasSize(Interview.MAX_TITLE);
        assertThat(interview.getAnswers()).containsExactly(
                new InterviewAnswer(InterviewAnswer.FEATURE_REQUEST, "New feature request", request));
        assertThat(interview.isFinishedProjectInterview()).isFalse();
    }

    @Test
    void templateWithoutQuestionsCannotStartAnInterview() {
        InterviewTemplate empty = new InterviewTemplate("Empty", InterviewKind.PROJECT, List.of(), false, T0);
        assertThatThrownBy(() -> new Interview(PROJECT, empty, null, "alice", T0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void inadequateAnswerGetsAFollowUpWithinItsBudgetThenMovesOn() {
        Interview interview = new Interview(PROJECT, template(InterviewKind.PROJECT), null, "alice", T0);

        InterviewQuestion question = interview.recordAnswer(QUESTIONS, "  vague  ", T1);
        assertThat(question.id()).isEqualTo("goal");
        interview.applyAssessment(QUESTIONS, false, " Which metric? ", T1);
        assertThat(interview.getCurrentQuestion()).isEqualTo("Which metric?");
        assertThat(interview.getFollowUps()).isEqualTo(1);
        assertThat(interview.getQuestionIndex()).isZero();
        assertThat(interview.getAnswers()).containsExactly(new InterviewAnswer("goal", "Goal?", "vague"));

        interview.recordAnswer(QUESTIONS, "still vague", T1);
        interview.applyAssessment(QUESTIONS, false, "Again?", T1);
        assertThat(interview.getQuestionIndex()).isEqualTo(1);
        assertThat(interview.getFollowUps()).isZero();
        assertThat(interview.getCurrentQuestion()).isEqualTo("Scope?");
        assertThat(interview.getAnswers().get(1).question()).isEqualTo("Which metric?");
    }

    @Test
    void blankFollowUpFallsBackToADefaultQuestion() {
        Interview interview = new Interview(PROJECT, template(InterviewKind.PROJECT), null, "alice", T0);
        interview.recordAnswer(QUESTIONS, "a", T1);
        interview.applyAssessment(QUESTIONS, false, " ", T1);
        assertThat(interview.getCurrentQuestion()).isEqualTo(Interview.DEFAULT_FOLLOW_UP);
        interview.recordAnswer(QUESTIONS, "b", T1);
        interview.applyAssessment(QUESTIONS, true, null, T1);
        interview.recordAnswer(QUESTIONS, "c", T1);
        interview.applyAssessment(QUESTIONS, false, null, T1);
        assertThat(interview.getStatus()).isEqualTo(InterviewStatus.COMPLETE);
        assertThat(interview.getCurrentQuestion()).isEmpty();
        assertThat(interview.isFinishedProjectInterview()).isTrue();
    }

    @Test
    void asynchronousAssessmentCanBeAppliedOrRejected() {
        Interview interview = new Interview(PROJECT, template(InterviewKind.PROJECT), null, "alice", T0);
        interview.recordAnswer(QUESTIONS, "answer", T1);
        interview.awaitAssessment("run-1", T1);
        assertThat(interview.getStatus()).isEqualTo(InterviewStatus.ASSESSING);
        assertThat(interview.getAssistantRunId()).isEqualTo("run-1");
        assertThatThrownBy(() -> interview.recordAnswer(QUESTIONS, "again", T1))
                .isInstanceOf(IllegalStateException.class);

        interview.rejectAssessment("x".repeat(2000), T1);
        assertThat(interview.getStatus()).isEqualTo(InterviewStatus.ACTIVE);
        assertThat(interview.getAnswers()).isEmpty();
        assertThat(interview.getAssistantRunId()).isNull();
        assertThat(interview.getAssistantMessage()).hasSize(Interview.MAX_MESSAGE);

        interview.recordAnswer(QUESTIONS, "answer", T1);
        assertThat(interview.getAssistantMessage()).isNull();
        interview.awaitAssessment("run-2", T1);
        interview.applyAssessment(QUESTIONS, true, null, T1);
        assertThat(interview.getQuestionIndex()).isEqualTo(1);
        assertThat(interview.getAssistantRunId()).isNull();
    }

    @Test
    void generationCanRunAsynchronouslyFailAndSucceed() {
        Interview interview = completed();
        UUID templateId = UUID.randomUUID();

        interview.awaitGeneration("run-3", templateId, "wf-1", T1);
        assertThat(interview.getStatus()).isEqualTo(InterviewStatus.GENERATING);
        assertThat(interview.getGenerationTemplateId()).isEqualTo(templateId);
        assertThat(interview.getGenerationWorkflowId()).isEqualTo("wf-1");

        interview.generationFailed(null, T1);
        assertThat(interview.getStatus()).isEqualTo(InterviewStatus.COMPLETE);
        assertThat(interview.getAssistantMessage()).isNull();

        interview.markGenerated(T1);
        assertThat(interview.getStatus()).isEqualTo(InterviewStatus.GENERATED);
        assertThat(interview.isFinishedProjectInterview()).isTrue();
        assertThatThrownBy(() -> interview.awaitGeneration("run-4", templateId, "wf", T1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Interview is GENERATED");
    }

    private static Interview completed() {
        Interview interview = new Interview(PROJECT, template(InterviewKind.PROJECT), null, "alice", T0);
        for (int i = 0; i < QUESTIONS.size(); i++) {
            interview.recordAnswer(QUESTIONS, "answer " + i, T1);
            interview.applyAssessment(QUESTIONS, true, null, T1);
        }
        return interview;
    }

    // ── DiscoverySpec ──────────────────────────────────────────────────────────

    @Test
    void specMovesFromDraftThroughApprovalAndDispatchToDone() {
        UUID dependency = UUID.randomUUID();
        UUID interviewId = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        DiscoverySpec spec = new DiscoverySpec(id, PROJECT, interviewId, 7, "Title", "title", "# body",
                List.of(dependency), "alice", T0);
        assertThat(spec.getId()).isEqualTo(id);
        assertThat(spec.getProjectId()).isEqualTo(PROJECT);
        assertThat(spec.getInterviewId()).isEqualTo(interviewId);
        assertThat(spec.getOrdinal()).isEqualTo(7);
        assertThat(spec.getSlug()).isEqualTo("title");
        assertThat(spec.getBody()).isEqualTo("# body");
        assertThat(spec.getDependsOn()).containsExactly(dependency);
        assertThat(spec.getCreatedBy()).isEqualTo("alice");
        assertThat(spec.getCreatedAt()).isEqualTo(T0);
        assertThat(spec.getStatus()).isEqualTo(DiscoverySpecStatus.DRAFT);

        spec.approve("001-title/spec.md", "spec/001-title", "abc", "https://pr", "bob", T1);
        assertThat(spec.getStatus()).isEqualTo(DiscoverySpecStatus.APPROVED);
        assertThat(spec.getSpecFile()).isEqualTo("001-title/spec.md");
        assertThat(spec.getBranch()).isEqualTo("spec/001-title");
        assertThat(spec.getCommitHash()).isEqualTo("abc");
        assertThat(spec.getPullRequestUrl()).isEqualTo("https://pr");
        assertThat(spec.getApprovedBy()).isEqualTo("bob");
        assertThat(spec.getApprovedAt()).isEqualTo(T1);

        UUID item = UUID.randomUUID();
        spec.dispatch(item, "carol", T1);
        assertThat(spec.getStatus()).isEqualTo(DiscoverySpecStatus.DISPATCHED);
        assertThat(spec.getQueueItemId()).isEqualTo(item);
        assertThat(spec.getDispatchedBy()).isEqualTo("carol");
        assertThat(spec.getDispatchedAt()).isEqualTo(T1);

        spec.returnToApproved(T1);
        assertThat(spec.getStatus()).isEqualTo(DiscoverySpecStatus.APPROVED);
        assertThat(spec.getQueueItemId()).isNull();
        assertThat(spec.getDispatchedBy()).isNull();
        assertThat(spec.getDispatchedAt()).isNull();

        spec.dispatch(item, "carol", T1);
        spec.markDone(T1);
        assertThat(spec.getStatus()).isEqualTo(DiscoverySpecStatus.DONE);
        assertThat(spec.getUpdatedAt()).isEqualTo(T1);
        assertThatThrownBy(() -> spec.approve("f", "b", "c", null, "x", T1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Spec is DONE, expected DRAFT");
    }

    // ── DependencyGraph ────────────────────────────────────────────────────────

    private static DependencyGraph.Node node(UUID id, DiscoverySpecStatus status, UUID... dependsOn) {
        return new DependencyGraph.Node(id, "spec " + id, status, List.of(dependsOn));
    }

    @Test
    void graphOrdersTopologicallyKeepingInputOrderForTiesAndMarksReadyNodes() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        UUID d = UUID.randomUUID();
        DependencyGraph.Graph graph = DependencyGraph.of(List.of(
                node(c, DiscoverySpecStatus.APPROVED, a, b),
                node(a, DiscoverySpecStatus.DONE),
                node(b, DiscoverySpecStatus.APPROVED),
                node(d, DiscoverySpecStatus.APPROVED, a)));

        assertThat(graph.topologicalOrder()).containsExactly(a, b, c, d);
        assertThat(graph.nodes()).extracting(DependencyGraph.GraphNode::ready).containsExactly(false, false, true, true);
    }

    @Test
    void graphRefusesInvalidEdges() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        assertThatThrownBy(() -> DependencyGraph.of(List.of(node(a, DiscoverySpecStatus.DRAFT),
                node(a, DiscoverySpecStatus.DRAFT)))).hasMessageStartingWith("Duplicate spec ID");
        assertThatThrownBy(() -> DependencyGraph.of(List.of(node(a, DiscoverySpecStatus.DRAFT, b))))
                .hasMessageStartingWith("Unknown dependency");
        assertThatThrownBy(() -> DependencyGraph.of(List.of(node(a, DiscoverySpecStatus.DRAFT, a))))
                .hasMessageStartingWith("Self dependency");
        assertThatThrownBy(() -> DependencyGraph.of(List.of(node(a, DiscoverySpecStatus.DRAFT),
                node(b, DiscoverySpecStatus.DRAFT, a, a)))).hasMessageStartingWith("Repeated dependency");
        assertThatThrownBy(() -> DependencyGraph.of(List.of(node(a, DiscoverySpecStatus.DRAFT, b),
                node(b, DiscoverySpecStatus.DRAFT, a)))).hasMessage("Dependency cycle detected");
    }

    @Test
    void nodeOfASpecCarriesItsGraphFacts() {
        UUID id = UUID.randomUUID();
        DiscoverySpec spec = new DiscoverySpec(id, PROJECT, UUID.randomUUID(), 1, "T", "t", "b", List.of(), "a", T0);
        assertThat(DependencyGraph.Node.of(spec))
                .isEqualTo(new DependencyGraph.Node(id, "T", DiscoverySpecStatus.DRAFT, List.of()));
    }

    // ── SpecNaming and SpecContent ─────────────────────────────────────────────

    @Test
    void slugIsLowercaseAsciiAndBounded() {
        assertThat(SpecNaming.slug("Ünïcode & Spaces -- OK!")).isEqualTo("unicode-spaces-ok");
        assertThat(SpecNaming.slug("!!!")).isEqualTo("feature");
        assertThat(SpecNaming.slug("a".repeat(64) + " b")).isEqualTo("a".repeat(64));
        assertThat(SpecNaming.slug("a".repeat(100))).hasSize(SpecNaming.MAX_SLUG);
    }

    @Test
    void renderSubstitutesOnlyTheWhitelistedPlaceholders() {
        UUID id = UUID.randomUUID();
        UUID dependency = UUID.randomUUID();
        String body = SpecContent.render("{{SPEC_ID}}|{{WORKFLOW_ID}}|{{TITLE}}|{{SUMMARY}}|{{DEPENDENCIES}}\n"
                        + "{{ACCEPTANCE_CRITERIA}}|{{OTHER}}", id, "wf-1", "Two\nlines", " Summary ",
                List.of(dependency), List.of("first\ncriterion", "second"));

        assertThat(body).isEqualTo(id + "|wf-1|Two lines|Summary|[" + dependency + "]\n"
                + "- [ ] first criterion\n- [ ] second|{{OTHER}}");
        assertThat(SpecContent.acceptanceCriteriaCount(body)).isEqualTo(2);
        assertThat(SpecContent.acceptanceCriteriaCount("* [x] done\n- [] no\n- [X] yes")).isEqualTo(2);
    }

    @Test
    void secretsAreDetected() {
        assertThat(SpecContent.containsSecret("plain text")).isFalse();
        assertThat(SpecContent.containsSecret("-----BEGIN RSA PRIVATE KEY-----")).isTrue();
        assertThat(SpecContent.containsSecret("key AKIAABCDEFGHIJKLMNOP")).isTrue();
        assertThat(SpecContent.containsSecret("ghp_" + "a".repeat(36))).isTrue();
        assertThat(SpecContent.containsSecret("glpat-" + "a".repeat(20))).isTrue();
        assertThat(SpecContent.containsSecret("xoxb-1234567890")).isTrue();
    }
}
