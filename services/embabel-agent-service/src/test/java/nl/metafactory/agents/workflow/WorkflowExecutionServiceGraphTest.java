package nl.metafactory.agents.workflow;

import nl.metafactory.agents.config.GraphExecutionProperties;
import nl.metafactory.agents.gitworkspace.GitWorkspaceProperties;
import nl.metafactory.agents.gitworkspace.GitWorkspaceTickets;
import nl.metafactory.agents.model.AgentRun;
import nl.metafactory.agents.model.AgentRunRequest;
import nl.metafactory.agents.model.RunInitiator;
import nl.metafactory.agents.orchestration.AgentOrchestrator;
import nl.metafactory.agents.policy.PolicyDecisionService;
import nl.metafactory.agents.policy.model.PolicyDecision;
import nl.metafactory.agents.security.CurrentUserProvider;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import nl.metafactory.agents.workflow.model.WorkflowStartInput;
import nl.metafactory.agents.workflow.model.WorkflowStartResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Start dispatch: a chain graph stays on the linear loop, a branching graph goes to the interpreter behind the flag. */
class WorkflowExecutionServiceGraphTest {

    private final WorkflowDefinitionRepository repository = mock(WorkflowDefinitionRepository.class);
    private final AgentOrchestrator orchestrator = mock(AgentOrchestrator.class);
    private final PolicyDecisionService policy = mock(PolicyDecisionService.class);
    private final GraphExecutionProperties properties = new GraphExecutionProperties();
    private WorkflowExecutionService service;

    private static PolicyDecision decision(boolean allowed) {
        return new PolicyDecision(allowed, allowed ? "ok" : "denied", false, "low", List.of(), null, null, null, Instant.now(), false, null);
    }

    @BeforeEach
    void setUp() {
        var user = mock(CurrentUserProvider.class);
        when(user.currentUsername()).thenReturn(Optional.of("alice"));
        service = new WorkflowExecutionService(repository, mock(AgentSpecRepository.class), mock(SubagentSpecRepository.class),
                mock(SkillSpecRepository.class), orchestrator, policy, user, new GitWorkspaceTickets(new GitWorkspaceProperties()), properties);
        when(policy.canStartWorkflow(any())).thenReturn(decision(true));
        when(policy.canUseAgent(any())).thenReturn(decision(true));
        when(orchestrator.start(any())).thenReturn(new AgentRun("run-1", "c", "s", "", "RUNNING", Instant.now(), List.of(), List.of(), null, null, null, null));
    }

    private static Map<String, Object> node(String id, String type, Map<String, Object> config) {
        return new LinkedHashMap<>(Map.of("id", id, "type", type, "config", config));
    }

    private static Map<String, Object> edge(String from, String to) {
        return Map.of("id", "e_" + from + "_" + to, "source", Map.of("node", from), "target", Map.of("node", to));
    }

    /** input -> a, input -> b (a branch the chain loop cannot run) -> output. */
    private static Map<String, Object> branching(String type) {
        var nodes = new ArrayList<Map<String, Object>>(List.of(node("input", "input", Map.of()),
                node("a", type, Map.of("agentRef", "local:a")), node("b", "agent", Map.of("agentRef", "local:b")),
                node("out", "output", Map.of("value", "x"))));
        return Map.of("nodes", nodes, "edges", List.of(edge("input", "a"), edge("input", "b"), edge("a", "out"), edge("b", "out")));
    }

    private static Map<String, Object> chain() {
        return Map.of("nodes", List.of(node("input", "input", Map.of()), node("a", "agent", Map.of("agentRef", "local:a")),
                node("out", "output", Map.of("value", "x"))), "edges", List.of(edge("input", "a"), edge("a", "out")));
    }

    private WorkflowStartResponse start(Map<String, Object> graph) {
        when(repository.findById("wf")).thenReturn(Optional.of(new WorkflowDefinition("wf", "n", "proj", null, "desc", List.of(), List.of(),
                List.of(), List.of(), null, null, false, null, "ACTIVE", null, null, null, null, graph, null)));
        return service.startWorkflow("wf", WorkflowStartInput.empty(), RunInitiator.trigger("test"));
    }

    @Test
    void aBranchingGraphIsBlockedWhileTheFlagIsOff() {
        var response = start(branching("agent"));

        assertThat(response.status()).isEqualTo("BLOCKED");
        assertThat(response.message()).startsWith("This workflow's graph is not executable yet");
        verify(orchestrator, never()).start(any());
    }

    @Test
    void aBranchingGraphGoesToTheInterpreterWhenTheFlagIsOn() {
        properties.setEnabled(true);

        var response = start(branching("agent"));

        assertThat(response.status()).isEqualTo("RUNNING");
        var request = ArgumentCaptor.forClass(AgentRunRequest.class);
        verify(orchestrator).start(request.capture());
        assertThat(request.getValue().graph()).isNotNull();
        assertThat(request.getValue().graph().triggerSource()).isEqualTo("dashboard-button");
        assertThat(request.getValue().agentIds()).containsExactly("local:a", "local:b");
        assertThat(request.getValue().approvalGate()).isNull();
    }

    @Test
    void aGraphWithANodeTypeTheRunnerCannotRunStaysBlockedEvenWithTheFlagOn() {
        properties.setEnabled(true);

        var response = start(branching("llm"));

        assertThat(response.status()).isEqualTo("BLOCKED");
        assertThat(response.message()).contains("not executable yet");
    }

    @Test
    void aChainGraphStaysOnTheLinearLoopWithTheFlagOff() {
        start(chain());

        var request = ArgumentCaptor.forClass(AgentRunRequest.class);
        verify(orchestrator).start(request.capture());
        assertThat(request.getValue().graph()).isNull();
        assertThat(request.getValue().agentIds()).containsExactly("local:a");
    }

    
    void aChainGraphRunsOnTheInterpreterWithTheFlagOn() {
        properties.setEnabled(true);

        start(chain());

        var request = ArgumentCaptor.forClass(AgentRunRequest.class);
        verify(orchestrator).start(request.capture());
        assertThat(request.getValue().graph()).isNotNull();
        assertThat(request.getValue().agentIds()).containsExactly("local:a");
        assertThat(request.getValue().approvalGate()).isNull();
    }

    @Test
    void theGraphStartIsBlockedOnlyWhenEveryAgentIsDenied() {
        properties.setEnabled(true);
        when(policy.canUseAgent(any())).thenReturn(decision(false));

        var response = start(branching("agent"));

        assertThat(response.status()).isEqualTo("BLOCKED");
        assertThat(response.message()).contains("All agents");
    }
}
