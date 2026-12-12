package nl.metafactory.agents.approval.model;

/**
 * Request-body shape for {@code POST /api/agent-runs/{runId}/approval-gate/decision} (embabel side).
 * {@code nodeId} is optional: graph runs with several approval nodes name the node; absent means the only open gate.
 */
public record ApprovalDecisionRequest(ApprovalDecisionKind decision, int iteration, String comment, String nodeId) {

    public ApprovalDecisionRequest(ApprovalDecisionKind decision, int iteration, String comment) {
        this(decision, iteration, comment, null);
    }
}
