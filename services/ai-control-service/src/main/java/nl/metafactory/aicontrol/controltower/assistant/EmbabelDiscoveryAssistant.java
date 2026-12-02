package nl.metafactory.aicontrol.controltower.assistant;

import nl.metafactory.aicontrol.client.AgentRunOutputDto;
import nl.metafactory.aicontrol.client.EmbabelAgentClient;
import nl.metafactory.aicontrol.client.WorkflowStartInputDto;
import nl.metafactory.aicontrol.client.WorkflowStartResponseDto;
import nl.metafactory.aicontrol.config.ControlTowerProperties;
import nl.metafactory.aicontrol.controltower.app.ControlTowerException;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant;
import nl.metafactory.aicontrol.controltower.domain.InterviewAnswer;
import nl.metafactory.aicontrol.controltower.domain.InterviewQuestion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Runs assessment and decomposition as agent workflows in embabel-agent-service (the agents in
 * {@code agents/controltower}, the workflows {@code wf-discovery-assess} and {@code wf-discovery-decompose}). The
 * input is sent as the workflow prompt, the last agent's output must be the requested JSON object. Runs are
 * asynchronous: a step stays pending until the run has finished. Every start is policy-checked by the agent
 * service like any other workflow start; the agents have no tools.
 */
@Component
@ConditionalOnProperty(prefix = "openjcockpit.controltower.assistant", name = "mode", havingValue = "EMBABEL",
        matchIfMissing = true)
public class EmbabelDiscoveryAssistant implements DiscoveryAssistant {

    private static final Logger log = LoggerFactory.getLogger(EmbabelDiscoveryAssistant.class);

    private static final Set<String> FAILED = Set.of("FAILED", "DENIED", "BLOCKED", "TIMED_OUT", "RUN_STATE_LOST",
            "CANCELLED");
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    private final EmbabelAgentClient client;
    private final ControlTowerProperties properties;

    public EmbabelDiscoveryAssistant(EmbabelAgentClient client, ControlTowerProperties properties) {
        this.client = client;
        this.properties = properties;
    }

    @Override
    public Step<Assessment> assess(InterviewQuestion question, String answer, List<InterviewAnswer> history) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("task", "assess-answer");
        input.put("question", question.text());
        input.put("completionCriteria", question.completionCriteria());
        input.put("answer", answer);
        input.put("conversation", history);
        return start(properties.getAssistant().getAssessWorkflowId(), input);
    }

    @Override
    public Step<DecompositionPlan> decompose(String projectContext, List<InterviewAnswer> answers) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("task", "decompose-into-specs");
        input.put("maxSpecs", properties.getMaxSpecsPerGeneration());
        input.put("projectContext", projectContext);
        input.put("interview", answers);
        return start(properties.getAssistant().getDecomposeWorkflowId(), input);
    }

    @Override
    public Step<Assessment> resumeAssessment(String runId) {
        return resume(runId, Assessment.class);
    }

    @Override
    public Step<DecompositionPlan> resumeDecomposition(String runId) {
        return resume(runId, DecompositionPlan.class);
    }

    private <T> Step<T> start(String workflowId, Map<String, Object> input) {
        WorkflowStartResponseDto response;
        try {
            response = client.startWorkflow(workflowId, new WorkflowStartInputDto(JSON.writeValueAsString(input),
                    null, null, null, null, null, null));
        } catch (RuntimeException e) {
            log.warn("Discovery assistant workflow {} could not be started: {}", workflowId, e.getMessage());
            throw new ControlTowerException(ControlTowerException.Code.EMBABEL_UNAVAILABLE,
                    "The discovery assistant (workflow " + workflowId + ") could not be started", e);
        }
        if (response == null || response.executionId() == null || response.executionId().isBlank()) {
            return new Step.Failed<>("The discovery assistant (workflow " + workflowId + ") did not start");
        }
        if (FAILED.contains(normalize(response.status()))) {
            return new Step.Failed<>(response.message() != null && !response.message().isBlank()
                    ? response.message() : "The discovery assistant run was " + normalize(response.status()));
        }
        return new Step.Pending<>(response.executionId());
    }

    private <T> Step<T> resume(String runId, Class<T> type) {
        String status = client.getLatestRun(runId).map(run -> normalize(run.status())).orElse("UNKNOWN");
        if (FAILED.contains(status)) {
            return new Step.Failed<>("The discovery assistant run ended as " + status);
        }
        if (!status.equals("COMPLETED")) {
            return new Step.Pending<>(runId);
        }
        List<AgentRunOutputDto> outputs = client.getAgentRunOutputs(runId);
        String output = outputs.stream().max(Comparator.comparingInt(AgentRunOutputDto::position))
                .map(AgentRunOutputDto::output).orElse(null);
        T value = parse(output, type);
        return value == null
                ? new Step.Failed<>("The discovery assistant did not return the expected JSON")
                : new Step.Done<>(value);
    }

    /** The JSON object in an agent's output, tolerating surrounding prose or a Markdown code fence. */
    static <T> T parse(String output, Class<T> type) {
        if (output == null) {
            return null;
        }
        int start = output.indexOf('{');
        int end = output.lastIndexOf('}');
        if (start < 0 || end < start) {
            return null;
        }
        try {
            return JSON.readValue(output.substring(start, end + 1), type);
        } catch (JacksonException e) {
            return null;
        }
    }

    private static String normalize(String status) {
        return status == null ? "UNKNOWN" : status.strip().toUpperCase(Locale.ROOT);
    }
}
