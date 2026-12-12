package nl.metafactory.aicontrol.client;

import com.fasterxml.jackson.annotation.JsonInclude;

/** {@code placementNodeId}: graph workflows anchor an orb to an agent node; set by the backend when the graph is saved. */
public record WorkflowOrbDto(String workflowId, WorkflowOrbMode mode, String placementStage,
                             @JsonInclude(JsonInclude.Include.NON_NULL) String placementNodeId) {

    public WorkflowOrbDto(String workflowId, WorkflowOrbMode mode, String placementStage) {
        this(workflowId, mode, placementStage, null);
    }
}
