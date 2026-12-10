package nl.metafactory.agents.workflow.agents;

/**
 * The workflow run's side of one long agent invocation: whether the run was asked to stop (the invoker then cancels
 * the agent's task), and notices while the agent winds down without having stopped yet.
 */
public interface AgentRunObserver {

    /** Never stops, reports nothing. */
    AgentRunObserver NONE = new AgentRunObserver() {
    };

    /** True once the workflow run was asked to stop; checked on every poll. */
    default boolean stopRequested() {
        return false;
    }

    /**
     * The agent was asked to stop (by this run, or because its runtime shuts down) and is still finishing its current
     * step; {@code message} says why and what it waits for. Called once per stopping reason.
     */
    default void stopping(String message) {
    }
}
