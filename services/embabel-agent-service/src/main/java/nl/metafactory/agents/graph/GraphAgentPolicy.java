package nl.metafactory.agents.graph;

import nl.metafactory.agents.orchestration.PipelineState;

import java.util.Optional;

/**
 * Policy for one agent node of a graph run, evaluated at the moment the node would execute (graph-execution
 * spec section 7, decision 1). A denial fails that node's branch only.
 */
public interface GraphAgentPolicy {

    /** Every agent allowed; used where no policy service is wired (unit tests). */
    GraphAgentPolicy ALLOW_ALL = (state, agentRef) -> Optional.empty();

    /** The reason {@code agentRef} may not run in this run, or empty when it may. */
    Optional<String> denial(PipelineState state, String agentRef);
}
