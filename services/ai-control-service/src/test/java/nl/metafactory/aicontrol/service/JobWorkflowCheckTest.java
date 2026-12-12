package nl.metafactory.aicontrol.service;

import nl.metafactory.aicontrol.client.EmbabelAgentClient;
import nl.metafactory.aicontrol.client.WorkflowDefinitionDto;
import nl.metafactory.aicontrol.model.GitWorkspaceJobErrorCode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JobWorkflowCheckTest {

    final EmbabelAgentClient client = mock(EmbabelAgentClient.class);
    final JobWorkflowCheck check = new JobWorkflowCheck(client);

    static final Map<String, Object> WITH_AGENT = Map.of("nodes", List.of(Map.of("id", "agent_1", "type", "agent")));
    static final Map<String, Object> WITHOUT_AGENT = Map.of("nodes", List.of(Map.of("id", "start", "type", "input")));

    @Test
    void workflowWithLinkedAgentsPasses() {
        when(client.getWorkflow("wf-1")).thenReturn(Optional.of(mock(WorkflowDefinitionDto.class)));
        when(client.getWorkflowGraph("wf-1")).thenReturn(Optional.of(WITH_AGENT));
        assertThat(check.problem("wf-1")).isEmpty();
    }

    @Test
    void unknownOrBlankWorkflowIsNotFound() {
        when(client.getWorkflow("nope")).thenReturn(Optional.empty());
        assertThat(check.problem("nope")).get().extracting(e -> e.code()).isEqualTo(GitWorkspaceJobErrorCode.WORKFLOW_NOT_FOUND);
        assertThat(check.problem(" ")).get().extracting(e -> e.code()).isEqualTo(GitWorkspaceJobErrorCode.WORKFLOW_NOT_FOUND);
    }

    @Test
    void workflowWithoutAgentsIsRejected() {
        when(client.getWorkflow("wf-empty")).thenReturn(Optional.of(mock(WorkflowDefinitionDto.class)));
        when(client.getWorkflowGraph("wf-empty")).thenReturn(Optional.of(WITHOUT_AGENT));
        assertThat(check.problem("wf-empty")).get().extracting(e -> e.code())
                .isEqualTo(GitWorkspaceJobErrorCode.WORKFLOW_HAS_NO_AGENTS);
    }
}
