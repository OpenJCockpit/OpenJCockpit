package nl.metafactory.agents.workflowtrigger;

import nl.metafactory.agents.config.WorkflowTriggerProperties;
import nl.metafactory.agents.domain.SpecContent;
import nl.metafactory.agents.graph.GraphRunState;
import nl.metafactory.agents.model.AgentRunRequest;
import nl.metafactory.agents.model.RunInitiator;
import nl.metafactory.agents.orchestration.AgentRunStore;
import nl.metafactory.agents.orchestration.PipelineState;
import nl.metafactory.agents.workflow.ChildWorkflowStarter;
import nl.metafactory.agents.workflow.WorkflowChainResolver;
import nl.metafactory.agents.workflow.WorkflowDefinitionRepository;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import nl.metafactory.agents.workflow.model.WorkflowOrb;
import nl.metafactory.agents.workflow.model.WorkflowOrbMode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Graph runs anchor orbs to a node id ({@code placementNodeId}); chain runs keep the agent reference. */
class WorkflowOrbRunnerGraphTest {

    private final WorkflowDefinitionRepository repository = mock(WorkflowDefinitionRepository.class);
    private final AgentRunStore store = mock(AgentRunStore.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<ChildWorkflowStarter> starter = mock(ObjectProvider.class);
    private final WorkflowOrbRunner runner = new WorkflowOrbRunner(repository, mock(WorkflowChainResolver.class),
            new WorkflowTriggerProperties(), new ChildWaitRegistry(), mock(DeadlineScheduler.class),
            mock(WorkflowTriggerCoordinator.class), store, starter);

    private PipelineState graphState() {
        var request = new AgentRunRequest("c", "spec", List.of("local:a"), "workflow:wf", "", null, null, null, null, "wf", null,
                RunInitiator.trigger("t"), List.of("wf"));
        var state = new PipelineState("run-1", new SpecContent("run-1", "spec.md", "spec", ""), Set.of("local:a"), request);
        state.setGraph(new GraphRunState(Map.of("nodes", List.of(), "edges", List.of()), "t"));
        return state;
    }

    private void definitionWith(WorkflowOrb... orbs) {
        when(repository.findById("wf")).thenReturn(Optional.of(new WorkflowDefinition("wf", "n", null, null, null, List.of(), List.of(),
                List.of(), List.of(), null, null, false, null, "ACTIVE", null, null, null, List.of(orbs))));
    }

    @Test
    void anOrbWithAnAmbiguousAnchorIsSkippedOnceWithAnEvent() {
        definitionWith(new WorkflowOrb("child", WorkflowOrbMode.PARALLEL, "local:a"));
        var state = graphState();

        assertThat(runner.runOrbsAnchoredTo(state, null)).isFalse();
        assertThat(runner.runOrbsAnchoredTo(state, "agent_1")).isFalse();

        verify(store).recordEvent(eq("run-1"), eq("workflow-orb"), any(), eq("SKIPPED"), eq(""));
        assertThat(state.orbDone("orb:0")).isTrue();
    }

    @Test
    void anOrbAnchoredToAnotherNodeIsLeftForThatNode() {
        definitionWith(new WorkflowOrb("child", WorkflowOrbMode.PARALLEL, "local:a", "agent_2"));
        var state = graphState();

        assertThat(runner.runOrbsAnchoredTo(state, "agent_1")).isFalse();

        verify(store, never()).recordEvent(any(), any(), any(), any(), any());
        assertThat(state.orbDone("orb:0")).isFalse();
    }
}
