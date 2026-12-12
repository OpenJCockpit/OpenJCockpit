package nl.metafactory.aicontrol.client;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** Graph runs add node ids, iterations and node states to the run the embabel service returns; chain runs omit them. */
class AgentRunDtoGraphFieldsTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void decodesNodeStatesAndEventNodeFields() {
        String json = """
                {"runId":"r","customerId":"c","specFile":"s","repositoryUrl":"","status":"COMPLETED_WITH_FAILURES",
                 "startedAt":"2024-01-01T00:00:00Z",
                 "events":[{"timestamp":"2024-01-01T00:00:00Z","agentId":"a#2","title":"t","status":"OK","evidenceRef":"",
                           "nodeId":"a","iteration":2}],
                 "generatedArtifacts":[],"nodeStates":{"a":{"status":"OK","iteration":2},"b":{"status":"FAILED","iteration":1}}}
                """;

        AgentRunDto run = mapper.readValue(json, AgentRunDto.class);

        assertThat(run.events().get(0).nodeId()).isEqualTo("a");
        assertThat(run.events().get(0).iteration()).isEqualTo(2);
        assertThat(run.nodeStates()).containsEntry("b", new NodeRunStateDto(NodeRunStatus.FAILED.name(), 1));
        assertThat(NodeRunStatus.values()).hasSize(6);
        assertThat(NodeRunStatus.valueOf("AWAITING_APPROVAL")).isNotNull();
    }

    @Test
    void chainRunsAndApprovalRequestsOmitTheGraphFields() {
        var event = new AgentEventDto(java.time.Instant.EPOCH, "local:a", "t", "OK", "");
        var run = new AgentRunDto("r", "c", "s", "", "RUNNING", java.time.Instant.EPOCH, java.util.List.of(event), java.util.List.of(),
                null, null, null, null);
        var request = new ApprovalDecisionRequestDto(ApprovalDecisionKind.ACCEPT, 1, null);
        var named = new ApprovalDecisionRequestDto(ApprovalDecisionKind.ACCEPT, 1, null, "review");
        var orb = new WorkflowOrbDto("w", WorkflowOrbMode.PARALLEL, null);

        assertThat(mapper.writeValueAsString(run)).doesNotContain("nodeStates").doesNotContain("nodeId");
        assertThat(mapper.writeValueAsString(request)).doesNotContain("nodeId");
        assertThat(mapper.writeValueAsString(named)).contains("\"nodeId\":\"review\"");
        assertThat(orb.placementNodeId()).isNull();
        assertThat(new WorkflowOrbDto("w", WorkflowOrbMode.PARALLEL, "local:a", "agent_1").placementNodeId()).isEqualTo("agent_1");
    }
}
