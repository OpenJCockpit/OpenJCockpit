package nl.metafactory.aicontrol.client;

import com.fasterxml.jackson.annotation.JsonInclude;

/** {@code nodeId} is optional: graph runs with several approval nodes name the node; absent means the only open gate. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApprovalDecisionRequestDto(ApprovalDecisionKind decision, int iteration, String comment, String nodeId) {

    public ApprovalDecisionRequestDto(ApprovalDecisionKind decision, int iteration, String comment) {
        this(decision, iteration, comment, null);
    }
}
