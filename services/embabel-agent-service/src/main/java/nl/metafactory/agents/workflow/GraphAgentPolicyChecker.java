package nl.metafactory.agents.workflow;

import nl.metafactory.agents.graph.GraphAgentPolicy;
import nl.metafactory.agents.model.RunInitiator;
import nl.metafactory.agents.orchestration.PipelineState;
import nl.metafactory.agents.policy.PolicyDecisionService;
import nl.metafactory.agents.policy.model.PolicyDecision;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * Per-node policy for graph runs (graph-execution spec section 7): the same checks as the start-time filter in
 * {@link WorkflowExecutionService}, evaluated for one agent when its node is about to execute. A skill the workflow
 * uses that is denied, a denied subagent whose parent is this agent, or a denied agent each deny just this node.
 */
@Component
public class GraphAgentPolicyChecker implements GraphAgentPolicy {

    private final WorkflowDefinitionRepository workflowRepository;
    private final SubagentSpecRepository subagentSpecRepository;
    private final PolicyDecisionService policyDecisionService;

    public GraphAgentPolicyChecker(WorkflowDefinitionRepository workflowRepository,
                                   SubagentSpecRepository subagentSpecRepository,
                                   PolicyDecisionService policyDecisionService) {
        this.workflowRepository = workflowRepository;
        this.subagentSpecRepository = subagentSpecRepository;
        this.policyDecisionService = policyDecisionService;
    }

    @Override
    public Optional<String> denial(PipelineState state, String agentRef) {
        var workflow = workflowRepository.findById(state.request().workflowId()).orElse(null);
        if (workflow == null) {
            return Optional.empty();
        }
        String trigger = state.graph().triggerSource();
        RunInitiator initiator = state.request().initiator();
        for (String skill : orEmpty(workflow.skillNames())) {
            PolicyDecision decision = policyDecisionService.canExecuteSkill(
                    WorkflowExecutionService.buildEntityContext(workflow, "skill.execute", null, null, skill, null, trigger, initiator));
            if (!decision.allowed()) {
                return Optional.of("skill " + skill + " denied (" + decision.reason() + ")");
            }
        }
        for (String subagent : orEmpty(workflow.subagentNames())) {
            var spec = subagentSpecRepository.findByName(subagent).orElse(null);
            if (spec != null && agentRef.equals(spec.parentAgent())) {
                PolicyDecision decision = policyDecisionService.canUseSubagent(
                        WorkflowExecutionService.buildEntityContext(workflow, "subagent.use", null, subagent, null, null, trigger, initiator));
                if (!decision.allowed()) {
                    return Optional.of("subagent " + subagent + " denied (" + decision.reason() + ")");
                }
            }
        }
        PolicyDecision decision = policyDecisionService.canUseAgent(
                WorkflowExecutionService.buildEntityContext(workflow, "agent.use", agentRef, null, null, null, trigger, initiator));
        return decision.allowed() ? Optional.empty() : Optional.of(decision.reason());
    }

    private static List<String> orEmpty(List<String> values) {
        return values == null ? List.of() : values;
    }
}
