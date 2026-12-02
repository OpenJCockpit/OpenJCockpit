package nl.metafactory.aicontrol.controltower.assistant;

import nl.metafactory.aicontrol.client.AgentRunDto;
import nl.metafactory.aicontrol.client.AgentRunOutputDto;
import nl.metafactory.aicontrol.client.EmbabelAgentClient;
import nl.metafactory.aicontrol.client.WorkflowStartInputDto;
import nl.metafactory.aicontrol.client.WorkflowStartResponseDto;
import nl.metafactory.aicontrol.config.ControlTowerProperties;
import nl.metafactory.aicontrol.controltower.app.ControlTowerException;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.Assessment;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.DecompositionPlan;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.Step;
import nl.metafactory.aicontrol.controltower.domain.InterviewAnswer;
import nl.metafactory.aicontrol.controltower.domain.InterviewQuestion;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EmbabelDiscoveryAssistantTest {

    private final EmbabelAgentClient client = mock(EmbabelAgentClient.class);
    private final ControlTowerProperties properties = new ControlTowerProperties();
    private final EmbabelDiscoveryAssistant assistant = new EmbabelDiscoveryAssistant(client, properties);
    private static final InterviewQuestion QUESTION = new InterviewQuestion("goal", "Goal?", true, 2, "measurable");

    private static WorkflowStartResponseDto started(String executionId, String status, String message) {
        return new WorkflowStartResponseDto("wf", executionId, status, Instant.now(), message);
    }

    private static AgentRunDto run(String status) {
        return new AgentRunDto("run-1", null, null, null, status, Instant.now(), List.of(), List.of(), null, null,
                null, null);
    }

    @Test
    void assessmentStartsTheAssessWorkflowWithTheQuestionAsJsonPrompt() {
        when(client.startWorkflow(eq("wf-discovery-assess"), any())).thenReturn(started("run-1", "RUNNING", null));

        Step<Assessment> step = assistant.assess(QUESTION, "answer",
                List.of(new InterviewAnswer("goal", "Goal?", "answer")));

        assertThat(step).isEqualTo(new Step.Pending<Assessment>("run-1"));
        ArgumentCaptor<WorkflowStartInputDto> input = ArgumentCaptor.forClass(WorkflowStartInputDto.class);
        verify(client).startWorkflow(eq("wf-discovery-assess"), input.capture());
        assertThat(input.getValue().prompt()).contains("\"task\":\"assess-answer\"", "\"question\":\"Goal?\"",
                "\"completionCriteria\":\"measurable\"", "\"conversation\":[{\"questionId\":\"goal\"");
        assertThat(input.getValue().projectId()).isNull();
    }

    @Test
    void decompositionStartsTheDecomposeWorkflowWithTheSpecLimit() {
        properties.getAssistant().setDecomposeWorkflowId("wf-custom");
        properties.setMaxSpecsPerGeneration(4);
        when(client.startWorkflow(eq("wf-custom"), any())).thenReturn(started("run-2", "STARTED", null));

        assertThat(assistant.decompose("context", List.of())).isEqualTo(new Step.Pending<DecompositionPlan>("run-2"));
        ArgumentCaptor<WorkflowStartInputDto> input = ArgumentCaptor.forClass(WorkflowStartInputDto.class);
        verify(client).startWorkflow(eq("wf-custom"), input.capture());
        assertThat(input.getValue().prompt()).contains("\"maxSpecs\":4", "\"projectContext\":\"context\"");
    }

    @Test
    void aStartThatIsRefusedOrBrokenIsReported() {
        when(client.startWorkflow(any(), any())).thenReturn(started("run-1", "BLOCKED", "Denied by policy"));
        assertThat(assistant.assess(QUESTION, "a", List.of())).isEqualTo(new Step.Failed<>("Denied by policy"));

        when(client.startWorkflow(any(), any())).thenReturn(started("run-1", " failed ", " "));
        assertThat(assistant.assess(QUESTION, "a", List.of()))
                .isEqualTo(new Step.Failed<>("The discovery assistant run was FAILED"));

        when(client.startWorkflow(any(), any())).thenReturn(started("run-1", null, null));
        assertThat(assistant.assess(QUESTION, "a", List.of())).isEqualTo(new Step.Pending<>("run-1"));

        when(client.startWorkflow(any(), any())).thenReturn(started(" ", "RUNNING", null));
        assertThat(assistant.assess(QUESTION, "a", List.of())).isInstanceOf(Step.Failed.class);
        when(client.startWorkflow(any(), any())).thenReturn(started(null, "RUNNING", null));
        assertThat(assistant.assess(QUESTION, "a", List.of())).isInstanceOf(Step.Failed.class);
        when(client.startWorkflow(any(), any())).thenReturn(null);
        assertThat(assistant.assess(QUESTION, "a", List.of())).isInstanceOf(Step.Failed.class);

        when(client.startWorkflow(any(), any())).thenThrow(new IllegalStateException("connection refused"));
        assertThatThrownBy(() -> assistant.assess(QUESTION, "a", List.of()))
                .isInstanceOfSatisfying(ControlTowerException.class, e -> assertThat(e.getCode())
                        .isEqualTo(ControlTowerException.Code.EMBABEL_UNAVAILABLE));
    }

    @Test
    void resumingReadsTheLastAgentsOutputOnceTheRunCompleted() {
        when(client.getLatestRun("run-1")).thenReturn(Optional.of(run("RUNNING")));
        assertThat(assistant.resumeAssessment("run-1")).isEqualTo(new Step.Pending<>("run-1"));
        when(client.getLatestRun("run-1")).thenReturn(Optional.empty());
        assertThat(assistant.resumeAssessment("run-1")).isEqualTo(new Step.Pending<>("run-1"));
        when(client.getLatestRun("run-1")).thenReturn(Optional.of(run("TIMED_OUT")));
        assertThat(assistant.resumeAssessment("run-1"))
                .isEqualTo(new Step.Failed<>("The discovery assistant run ended as TIMED_OUT"));

        when(client.getLatestRun("run-1")).thenReturn(Optional.of(run("completed")));
        when(client.getAgentRunOutputs("run-1")).thenReturn(List.of(
                new AgentRunOutputDto("later", 2, "```json\n{\"adequate\": false, \"followUpQuestion\": \"Why?\","
                        + " \"extra\": 1}\n```"),
                new AgentRunOutputDto("earlier", 1, "{\"adequate\": true}")));
        assertThat(assistant.resumeAssessment("run-1")).isEqualTo(new Step.Done<>(new Assessment(false, "Why?")));

        when(client.getAgentRunOutputs("run-1")).thenReturn(List.of(new AgentRunOutputDto("a", 1,
                "{\"specs\":[{\"title\":\"T\",\"summary\":\"S\",\"acceptanceCriteria\":[\"a\",\"b\"],"
                        + "\"dependsOnIndexes\":[],\"existingDependencyIds\":[]}]}")));
        Step<DecompositionPlan> plan = assistant.resumeDecomposition("run-1");
        assertThat(plan).isInstanceOfSatisfying(Step.Done.class, done ->
                assertThat(((DecompositionPlan) done.value()).specs().getFirst().title()).isEqualTo("T"));

        when(client.getAgentRunOutputs("run-1")).thenReturn(List.of());
        assertThat(assistant.resumeAssessment("run-1"))
                .isEqualTo(new Step.Failed<>("The discovery assistant did not return the expected JSON"));
    }

    @Test
    void outputWithoutAValidJsonObjectParsesToNothing() {
        assertThat(EmbabelDiscoveryAssistant.parse(null, Assessment.class)).isNull();
        assertThat(EmbabelDiscoveryAssistant.parse("no json here", Assessment.class)).isNull();
        assertThat(EmbabelDiscoveryAssistant.parse("} reversed {", Assessment.class)).isNull();
        assertThat(EmbabelDiscoveryAssistant.parse("{\"adequate\": \"maybe\"", Assessment.class)).isNull();
        assertThat(EmbabelDiscoveryAssistant.parse("{not: json}", Assessment.class)).isNull();
    }
}
