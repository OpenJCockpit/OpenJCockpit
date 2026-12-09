package nl.metafactory.aicontrol.controltower.app;

import nl.metafactory.aicontrol.client.EmbabelAgentClient;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.Assessment;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.DecompositionPlan;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.SpecProposal;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.Step;
import nl.metafactory.aicontrol.model.DiscoverySpecDto;
import nl.metafactory.aicontrol.model.DiscoverySpecGenerationRequest;
import nl.metafactory.aicontrol.model.InterviewDto;
import nl.metafactory.aicontrol.model.InterviewStartRequest;
import nl.metafactory.aicontrol.model.InterviewStatus;
import nl.metafactory.aicontrol.model.InterviewTemplateDto;
import nl.metafactory.aicontrol.model.Project;
import nl.metafactory.aicontrol.repository.ProjectRepository;
import nl.metafactory.aicontrol.service.ProjectSpecService;
import nl.metafactory.common.policy.DiscoveryDecisionResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The asynchronous assistant paths of ControlTower, against the real services and schema. */
@SpringBootTest
@Import(ControlTowerAsyncFlowTest.Clocks.class)
class ControlTowerAsyncFlowTest {

    /** A clock the test can move forward. */
    static final class MovableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @TestConfiguration
    static class Clocks {
        @Bean
        MovableClock movableClock() {
            return new MovableClock();
        }
    }

    private static final String LONG = "A sufficiently detailed answer with measurable outcomes.";

    @Autowired InterviewService interviews;
    @Autowired DiscoverySpecService specs;
    @Autowired DiscoveryTemplateService templates;
    @Autowired ProjectRepository projects;
    @Autowired JdbcTemplate jdbc;
    @Autowired MovableClock clock;
    @MockitoBean DiscoveryAssistant assistant;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean EmbabelAgentClient embabel;
    @MockitoBean ProjectSpecService projectSpecs;

    UUID projectId;
    UUID projectTemplate;

    /** The H2 database is shared by every test context: leave no rows that reference other tests' projects. */
    @AfterEach
    void removeDiscoveryRows() {
        for (String sql : List.of("delete from discovery_specs", "delete from discovery_interviews", 
                "delete from discovery_interview_templates where built_in = false",
                "delete from discovery_spec_templates where built_in = false")) {
            jdbc.update(sql);
        }
    }

    @BeforeEach
    void setUp() {
        for (String sql : List.of("delete from discovery_specs", "delete from discovery_interviews",
                "delete from discovery_interview_templates where built_in = false")) {
            jdbc.update(sql);
        }
        Project project = new Project();
        project.setName("async-" + UUID.randomUUID());
        projectId = projects.save(project).getId();
        projectTemplate = templates.listTemplates().stream().filter(t -> t.name().equals("Project discovery"))
                .map(InterviewTemplateDto::id).findFirst().orElseThrow();
        when(assistant.assess(any(), anyString(), any()))
                .thenReturn(new Step.Done<>(new Assessment(true, null)));
    }

    private InterviewDto started() {
        return interviews.start(projectId, new InterviewStartRequest(projectTemplate, null));
    }

    private InterviewDto completed() {
        InterviewDto interview = started();
        for (int i = 0; i < 4; i++) {
            interview = interviews.answer(projectId, interview.id(), LONG);
        }
        assertThat(interview.status()).isEqualTo(InterviewStatus.COMPLETE);
        return interview;
    }

    private static SpecProposal proposal(String title, List<Integer> dependsOn, List<String> existing) {
        return new SpecProposal(title, "Summary of " + title, List.of("first", "second"), dependsOn, existing);
    }

    private void bumpInterviewVersion() {
        jdbc.update("update discovery_interviews set version = version + 1");
    }

    @Test
    void anUnknownProjectIsReported() {
        assertThatThrownBy(() -> interviews.list(UUID.randomUUID()))
                .isInstanceOfSatisfying(ControlTowerException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ControlTowerException.Code.PROJECT_NOT_FOUND));
    }

    // ── assessment ─────────────────────────────────────────────────────────────

    @Test
    void pendingAssessmentIsPickedUpWhenTheInterviewIsRead() {
        InterviewDto interview = started();
        when(assistant.assess(any(), anyString(), any())).thenReturn(new Step.Pending<>("run-1"));

        assertThat(interviews.answer(projectId, interview.id(), LONG).status()).isEqualTo(InterviewStatus.ASSESSING);
        assertThatThrownBy(() -> interviews.answer(projectId, interview.id(), LONG))
                .isInstanceOfSatisfying(ControlTowerException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ControlTowerException.Code.INTERVIEW_NOT_ACTIVE));

        when(assistant.resumeAssessment("run-1")).thenReturn(new Step.Pending<>("run-1"));
        assertThat(interviews.get(projectId, interview.id()).status()).isEqualTo(InterviewStatus.ASSESSING);

        when(assistant.resumeAssessment("run-1")).thenReturn(new Step.Done<>(new Assessment(false, "Which users?")));
        InterviewDto followUp = interviews.list(projectId).getFirst();
        assertThat(followUp.status()).isEqualTo(InterviewStatus.ACTIVE);
        assertThat(followUp.currentQuestion()).isEqualTo("Which users?");
        assertThat(followUp.answers()).hasSize(1);
    }

    @Test
    void failedUnreadableOrTimedOutAssessmentWithdrawsTheAnswer() {
        InterviewDto interview = started();
        when(assistant.assess(any(), anyString(), any())).thenReturn(new Step.Pending<>("run-1"));
        interviews.answer(projectId, interview.id(), LONG);
        when(assistant.resumeAssessment("run-1")).thenReturn(new Step.Failed<>("The run ended as FAILED"));

        InterviewDto failed = interviews.get(projectId, interview.id());
        assertThat(failed.status()).isEqualTo(InterviewStatus.ACTIVE);
        assertThat(failed.answers()).isEmpty();
        assertThat(failed.assistantMessage()).isEqualTo("The run ended as FAILED");

        interviews.answer(projectId, interview.id(), LONG);
        when(assistant.resumeAssessment("run-1")).thenThrow(new IllegalStateException("embabel down"));
        assertThat(interviews.get(projectId, interview.id()).status()).isEqualTo(InterviewStatus.ASSESSING);
        clock.advance(Duration.ofMinutes(31));
        InterviewDto timedOut = interviews.get(projectId, interview.id());
        assertThat(timedOut.status()).isEqualTo(InterviewStatus.ACTIVE);
        assertThat(timedOut.assistantMessage()).contains("did not answer in time");
    }

    @Test
    void assessmentThatCannotStartRecordsNothing() {
        InterviewDto interview = started();
        when(assistant.assess(any(), anyString(), any())).thenReturn(new Step.Failed<>("not started"));

        assertThatThrownBy(() -> interviews.answer(projectId, interview.id(), LONG))
                .isInstanceOfSatisfying(ControlTowerException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ControlTowerException.Code.EMBABEL_UNAVAILABLE));
        assertThat(interviews.get(projectId, interview.id()).answers()).isEmpty();
    }

    @Test
    void concurrentChangesAreDetected() {
        InterviewDto interview = started();
        when(assistant.assess(any(), anyString(), any())).thenAnswer(invocation -> {
            bumpInterviewVersion();
            return new Step.Done<>(new Assessment(true, null));
        });
        assertThatThrownBy(() -> interviews.answer(projectId, interview.id(), LONG))
                .isInstanceOfSatisfying(ControlTowerException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ControlTowerException.Code.INTERVIEW_BUSY));

        when(assistant.assess(any(), anyString(), any())).thenReturn(new Step.Pending<>("run-1"));
        interviews.answer(projectId, interview.id(), LONG);
        when(assistant.resumeAssessment("run-1")).thenAnswer(invocation -> {
            bumpInterviewVersion();
            return new Step.Done<>(new Assessment(true, null));
        });
        // Another reader resolved the run first: this read returns the stored state without failing.
        assertThat(interviews.get(projectId, interview.id()).status()).isEqualTo(InterviewStatus.ASSESSING);
    }

    // ── generation ─────────────────────────────────────────────────────────────

    @Test
    void pendingGenerationCreatesTheSpecsOnceTheRunFinished() {
        InterviewDto first = completed();
        when(assistant.decompose(anyString(), any()))
                .thenReturn(new Step.Done<>(new DecompositionPlan(List.of(proposal("Base", List.of(), List.of())))));
        interviews.generate(projectId, first.id(), null);
        UUID base = specs.list(projectId).getFirst().id();

        InterviewDto second = completed();
        when(assistant.decompose(anyString(), any())).thenReturn(new Step.Pending<>("run-9"));
        InterviewDto generating = interviews.generate(projectId, second.id(),
                new DiscoverySpecGenerationRequest(null, " "));
        assertThat(generating.status()).isEqualTo(InterviewStatus.GENERATING);
        verify(assistant).decompose(argThat(context -> context.contains("PROJECT INTERVIEWS:\nQ: ")
                && context.contains(base + " (DRAFT) Base")), any());

        when(assistant.resumeDecomposition("run-9")).thenReturn(new Step.Done<>(new DecompositionPlan(List.of(
                proposal("Next", List.of(), List.of(" " + base + " ")), proposal("Last", List.of(0), null)))));
        assertThat(interviews.get(projectId, second.id()).status()).isEqualTo(InterviewStatus.GENERATED);
        List<DiscoverySpecDto> all = specs.list(projectId);
        assertThat(all).extracting(DiscoverySpecDto::title).containsExactly("Base", "Next", "Last");
        assertThat(all.get(1).dependsOn()).containsExactly(base);
        assertThat(all.get(2).dependsOn()).containsExactly(all.get(1).id());
        assertThat(all.get(1).body()).contains("workflow_id: wf-spec-implement");
    }

    @Test
    void failedOrTimedOutGenerationCanBeRetried() {
        InterviewDto interview = completed();
        when(assistant.decompose(anyString(), any())).thenReturn(new Step.Pending<>("run-1"));
        interviews.generate(projectId, interview.id(), null);
        when(assistant.resumeDecomposition("run-1")).thenReturn(new Step.Failed<>("run DENIED"));
        assertThat(interviews.get(projectId, interview.id()))
                .extracting(InterviewDto::status, InterviewDto::assistantMessage)
                .containsExactly(InterviewStatus.COMPLETE, "run DENIED");

        interviews.generate(projectId, interview.id(), null);
        when(assistant.resumeDecomposition("run-1")).thenReturn(new Step.Pending<>("run-1"));
        clock.advance(Duration.ofHours(1));
        assertThat(interviews.get(projectId, interview.id()).assistantMessage()).contains("did not answer in time");

        when(assistant.decompose(anyString(), any())).thenReturn(new Step.Failed<>("not started"));
        assertThatThrownBy(() -> interviews.generate(projectId, interview.id(), null))
                .isInstanceOf(ControlTowerException.class);
    }

    @Test
    void untrustedPlansAreRefusedWithAReason() {
        InterviewDto interview = completed();
        String longTitle = "T".repeat(400);
        List<Object[]> cases = new ArrayList<>();
        cases.add(new Object[] {null, "Expected 1-6 narrow specs"});
        cases.add(new Object[] {new DecompositionPlan(null), "Expected 1-6 narrow specs"});
        cases.add(new Object[] {new DecompositionPlan(List.of()), "Expected 1-6 narrow specs"});
        cases.add(new Object[] {new DecompositionPlan(java.util.Collections.nCopies(7,
                proposal("x", List.of(), List.of()))), "Expected 1-6 narrow specs"});
        cases.add(new Object[] {new DecompositionPlan(List.of(new SpecProposal(" ", "s", List.of("a", "b"), null,
                null))), "at least 2 testable acceptance criteria"});
        cases.add(new Object[] {new DecompositionPlan(List.of(new SpecProposal("t", null, List.of("a", "b"), null,
                null))), "at least 2"});
        cases.add(new Object[] {new DecompositionPlan(List.of(new SpecProposal("t", "s", null, null, null))),
                "at least 2"});
        cases.add(new Object[] {new DecompositionPlan(List.of(new SpecProposal("t", "s", List.of("a"), null, null))),
                "at least 2"});
        cases.add(new Object[] {new DecompositionPlan(List.of(new SpecProposal("t", "s", List.of("a", " "), null,
                null))), "at least 2"});
        cases.add(new Object[] {new DecompositionPlan(List.of(proposal("t", java.util.Arrays.asList((Integer) null),
                null))), "earlier proposal"});
        cases.add(new Object[] {new DecompositionPlan(List.of(proposal("t", List.of(-1), null))), "earlier proposal"});
        cases.add(new Object[] {new DecompositionPlan(List.of(proposal("t", List.of(0), null))), "earlier proposal"});
        cases.add(new Object[] {new DecompositionPlan(List.of(proposal("t", null, List.of("not-a-uuid")))),
                "unknown existing spec: not-a-uuid"});
        cases.add(new Object[] {new DecompositionPlan(List.of(proposal("t", null,
                java.util.Arrays.asList((String) null)))), "unknown existing spec"});
        cases.add(new Object[] {new DecompositionPlan(List.of(proposal("t", null,
                List.of(UUID.randomUUID().toString())))), "unknown existing spec"});
        cases.add(new Object[] {new DecompositionPlan(List.of(proposal("a", null, null),
                proposal("b", List.of(0, 0), null))), "Repeated dependency"});
        for (Object[] c : cases) {
            when(assistant.decompose(anyString(), any())).thenReturn(new Step.Done<>((DecompositionPlan) c[0]));
            InterviewDto refused = interviews.generate(projectId, interview.id(), null);
            assertThat(refused.status()).isEqualTo(InterviewStatus.COMPLETE);
            assertThat(refused.assistantMessage()).startsWith("The generated specs were refused: ")
                    .contains((String) c[1]);
        }
        assertThat(specs.list(projectId)).isEmpty();

        when(assistant.decompose(anyString(), any())).thenReturn(new Step.Done<>(new DecompositionPlan(List.of(
                new SpecProposal(longTitle, "s", List.of("a", "b"), null, null)))));
        interviews.generate(projectId, interview.id(), null);
        assertThat(specs.list(projectId).getFirst().title()).hasSize(300);
    }

    // ── approval and the stored graph ────────────────────────────────────────────

    @Test
    void concurrentApprovalAndACorruptGraphAreReported() {
        InterviewDto interview = completed();
        when(assistant.decompose(anyString(), any())).thenReturn(new Step.Done<>(new DecompositionPlan(List.of(
                proposal("One", List.of(), List.of())))));
        interviews.generate(projectId, interview.id(), null);
        UUID specId = specs.list(projectId).getFirst().id();
        when(embabel.decideDiscoveryPolicy(any())).thenReturn(new DiscoveryDecisionResult(true, "ok", false));
        when(projectSpecs.publishNewSpecFolder(eq(projectId), any(), anyCollection(), anyString()))
                .thenAnswer(invocation -> {
                    jdbc.update("update discovery_specs set version = version + 1");
                    return new ProjectSpecService.PublishedSpecFolder("001-one/spec.md", "spec/001-one", "main",
                            "c", null);
                });
        assertThatThrownBy(() -> specs.approve(projectId, specId))
                .isInstanceOfSatisfying(ControlTowerException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(ControlTowerException.Code.SPEC_NOT_DRAFT);
                    assertThat(e.getMessage()).contains("spec/001-one");
                });

        jdbc.update("update discovery_specs set depends_on_json = ?", "[\"" + UUID.randomUUID() + "\"]");
        assertThatThrownBy(() -> specs.graph(projectId))
                .isInstanceOfSatisfying(ControlTowerException.class, e -> assertThat(e.getCode())
                        .isEqualTo(ControlTowerException.Code.INVALID_DEPENDENCIES));
    }
}
