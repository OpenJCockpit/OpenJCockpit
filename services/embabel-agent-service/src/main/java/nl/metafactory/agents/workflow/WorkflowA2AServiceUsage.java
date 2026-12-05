package nl.metafactory.agents.workflow;

import nl.metafactory.agents.a2a.services.A2AServiceUsage;
import nl.metafactory.agents.workflow.agents.AgentRef;
import org.springframework.stereotype.Component;

import java.util.List;

/** Reads the usage from the workflows' graphs, which are the only record of a workflow's agents. */
@Component
public class WorkflowA2AServiceUsage implements A2AServiceUsage {

    private final WorkflowDefinitionRepository repository;

    public WorkflowA2AServiceUsage(WorkflowDefinitionRepository repository) {
        this.repository = repository;
    }

    @Override
    public List<String> workflowsUsing(String serviceId) {
        return repository.findAll().stream()
                .filter(w -> WorkflowGraphRunPlanner.agentRefs(w.graph()).stream()
                        .map(AgentRef::parse)
                        .anyMatch(ref -> ref.filter(r -> serviceId.equals(r.provider())).isPresent()))
                .map(w -> w.id())
                .sorted()
                .toList();
    }
}
