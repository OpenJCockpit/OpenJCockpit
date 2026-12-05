package nl.metafactory.agents.workflow;

import nl.metafactory.agents.config.ApprovalGateProperties;
import nl.metafactory.agents.config.WorkflowDefinitionProperties;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** A service is in use when a workflow graph has an agent node that references one of its agents. */
class WorkflowA2AServiceUsageTest {

    private static WorkflowDefinition workflow(String id, List<String> agents) {
        return new WorkflowDefinition(id, id, null, "wg-1", null, agents, List.of(), List.of(), List.of(), null, null,
                false, null, "ACTIVE", null, null, null, null);
    }

    @Test
    void listsTheWorkflowsWhoseGraphReferencesAnAgentOfTheService(@TempDir Path root) {
        var props = new WorkflowDefinitionProperties();
        props.setPath(root.toString());
        var repository = new WorkflowDefinitionRepository(props, new YamlDefinitionStore(),
                new WorkflowGraphConverter(new ApprovalGateProperties()));
        repository.save(workflow("wf-b", List.of("a2a:acme:reviewer", "local:triage")));
        repository.save(workflow("wf-a", List.of("a2a:acme:writer")));
        repository.save(workflow("wf-c", List.of("a2a:other:reviewer", "local:acme")));

        assertThat(new WorkflowA2AServiceUsage(repository).workflowsUsing("acme")).containsExactly("wf-a", "wf-b");
        assertThat(new WorkflowA2AServiceUsage(repository).workflowsUsing("unused")).isEmpty();
    }

    @Test
    void agentRefsIgnoresNodesThatAreNotCatalogAgents() {
        assertThat(WorkflowGraphRunPlanner.agentRefs(null)).isEmpty();
        assertThat(WorkflowGraphRunPlanner.agentRefs(Map.of("nodes", List.of(
                Map.of("type", "agent", "config", Map.of("agentRef", "local:a")),
                Map.of("type", "agent", "config", Map.of("agentRef", "not-a-ref")),
                Map.of("type", "agent"),
                Map.of("type", "input"))))).containsExactly("local:a");
    }
}
