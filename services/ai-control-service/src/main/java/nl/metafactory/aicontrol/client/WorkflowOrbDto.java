package nl.metafactory.aicontrol.client;

/** {@code placementNodeId}: the agent node after whose first execution the orb runs; absent means the orb runs first. */
public record WorkflowOrbDto(String workflowId, WorkflowOrbMode mode, String placementNodeId) {
}
