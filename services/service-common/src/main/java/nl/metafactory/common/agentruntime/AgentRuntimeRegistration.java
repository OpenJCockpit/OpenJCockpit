package nl.metafactory.common.agentruntime;

/**
 * What a runtime reports about itself ({@link AgentRuntimeApi#RUNTIME_REGISTRATION}): the name to show and the base URL
 * the agent service reaches it on. Answered with 204 once stored; from then on the agent service checks its readiness.
 */
public record AgentRuntimeRegistration(String name, String baseUrl) {
}
