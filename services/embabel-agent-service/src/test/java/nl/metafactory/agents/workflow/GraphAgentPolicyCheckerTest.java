package nl.metafactory.agents.workflow;

import nl.metafactory.agents.domain.SpecContent;
import nl.metafactory.agents.graph.GraphRunState;
import nl.metafactory.agents.model.AgentRunRequest;
import nl.metafactory.agents.model.RunInitiator;
import nl.metafactory.agents.orchestration.PipelineState;
import nl.metafactory.agents.policy.PolicyDecisionService;
import nl.metafactory.agents.policy.model.PolicyDecision;
import nl.metafactory.agents.workflow.model.SubagentSpec;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GraphAgentPolicyCheckerTest {

    private final WorkflowDefinitionRepository repository = mock(WorkflowDefinitionRepository.class);
    private final SubagentSpecRepository subagents = mock(SubagentSpecRepository.class);
    private final PolicyDecisionService policy = mock(PolicyDecisionService.class);
    private final GraphAgentPolicyChecker checker = new GraphAgentPolicyChecker(repository, subagents, policy);
    private PipelineState state;

    private static PolicyDecision decision(boolean allowed, String reason) {
        return new PolicyDecision(allowed, reason, false, "low", List.of(), null, null, null, Instant.now(), false, null);
    }

    private void workflow(List<String> subagentNames, List<String> skillNames) {
        when(repository.findById("wf")).thenReturn(Optional.of(new WorkflowDefinition("wf", "n", "proj", null, null, List.of(),
                subagentNames, skillNames, List.of(), null, null, false, null, "ACTIVE", null, null, null, null)));
    }

    @BeforeEach
    void setUp() {
        var request = new AgentRunRequest("c", "spec", List.of("local:a"), "workflow:wf", "", null, null, null, null, "wf", null,
                RunInitiator.trigger("t"), List.of("wf"));
        state = new PipelineState("run-1", new SpecContent("run-1", "spec.md", "spec", ""), Set.of("local:a"), request);
        state.setGraph(new GraphRunState(Map.of("nodes", List.of(), "edges", List.of()), "dashboard-button"));
        when(policy.canExecuteSkill(any())).thenReturn(decision(true, "ok"));
        when(policy.canUseSubagent(any())).thenReturn(decision(true, "ok"));
        when(policy.canUseAgent(any())).thenReturn(decision(true, "ok"));
    }

    @Test
    void anAllowedAgentHasNoDenial() {
        workflow(List.of("sub"), List.of("skill"));
        when(subagents.findByName("sub")).thenReturn(Optional.of(new SubagentSpec("sub", "local:a", "d", "r", "i", List.of(), List.of(), "wf")));

        assertThat(checker.denial(state, "local:a")).isEmpty();
    }

    @Test
    void aDeniedAgentSkillOrSubagentOfThatAgentDeniesTheNode() {
        workflow(List.of("sub", "other", "ghost"), List.of("skill"));
        when(subagents.findByName("sub")).thenReturn(Optional.of(new SubagentSpec("sub", "local:a", "d", "r", "i", List.of(), List.of(), "wf")));
        when(subagents.findByName("other")).thenReturn(Optional.of(new SubagentSpec("other", "local:zzz", "d", "r", "i", List.of(), List.of(), "wf")));
        when(subagents.findByName("ghost")).thenReturn(Optional.empty());

        when(policy.canUseAgent(any())).thenReturn(decision(false, "agent no"));
        assertThat(checker.denial(state, "local:a")).contains("agent no");

        when(policy.canUseSubagent(any())).thenReturn(decision(false, "sub no"));
        assertThat(checker.denial(state, "local:a")).contains("subagent sub denied (sub no)");
        // a denied subagent only matters for its own parent agent
        assertThat(checker.denial(state, "local:b")).contains("agent no");

        when(policy.canExecuteSkill(any())).thenReturn(decision(false, "skill no"));
        assertThat(checker.denial(state, "local:a")).contains("skill skill denied (skill no)");
    }

    @Test
    void aWorkflowThatNoLongerExistsOrHasNoListsDeniesNothing() {
        when(repository.findById("wf")).thenReturn(Optional.empty());
        assertThat(checker.denial(state, "local:a")).isEmpty();
        workflow(null, null);
        assertThat(checker.denial(state, "local:a")).isEmpty();
    }
}
