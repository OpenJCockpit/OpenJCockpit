package nl.metafactory.agents.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record AgentRun(
        String runId,
        String customerId,
        String specFile,
        String repositoryUrl,
        String status,
        Instant startedAt,
        List<AgentEvent> events,
        List<String> generatedArtifacts,
        String workflowId,
        String startedBy,
        Instant completedAt,
        // workflow-execution-state-to-database: 12th component. Sanitised, bounded terminal
        // failure summary (RunFailureDiagnostics). MUST be null for every status other than
        // FAILED — AC-13. Never a raw exception message.
        String failureSummary
) {
    /** Graph runs: the state of every node that has events, keyed by node id; null for a chain run. */
    @JsonProperty("nodeStates")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public Map<String, NodeRunState> nodeStates() {
        return NodeRunState.fromEvents(events);
    }

    public AgentRun withEvents(List<AgentEvent> newEvents) {
        return new AgentRun(runId, customerId, specFile, repositoryUrl, status, startedAt, newEvents,
                generatedArtifacts, workflowId, startedBy, completedAt, failureSummary);
    }

    public AgentRun withGeneratedArtifacts(List<String> newGeneratedArtifacts) {
        return new AgentRun(runId, customerId, specFile, repositoryUrl, status, startedAt, events,
                newGeneratedArtifacts, workflowId, startedBy, completedAt, failureSummary);
    }

    public AgentRun withStatusAndCompletion(String newStatus, Instant newCompletedAt) {
        return new AgentRun(runId, customerId, specFile, repositoryUrl, newStatus, startedAt, events,
                generatedArtifacts, workflowId, startedBy, newCompletedAt, failureSummary);
    }

    public AgentRun withFailureSummary(String newFailureSummary) {
        return new AgentRun(runId, customerId, specFile, repositoryUrl, status, startedAt, events,
                generatedArtifacts, workflowId, startedBy, completedAt, newFailureSummary);
    }
}
