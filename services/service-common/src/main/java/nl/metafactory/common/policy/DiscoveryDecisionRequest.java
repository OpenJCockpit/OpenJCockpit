package nl.metafactory.common.policy;

import java.util.Map;

/**
 * A ControlTower (discovery) step that ai-control-service asks embabel-agent-service to decide on
 * ({@code POST /api/policy-decisions/discovery}). The user and their roles are taken from the relayed token, never
 * from this body. {@code attributes} carry only identifiers, counts and flags: never spec text or secrets.
 *
 * @param action     {@code discovery.spec.approve} or {@code discovery.queue.dispatch}
 * @param attributes e.g. {@code createdBy}, {@code acceptanceCriteriaCount}, {@code containsSecret}, {@code specCount}
 */
public record DiscoveryDecisionRequest(String action, String projectId, String projectName, String workflowId,
                                       Map<String, Object> attributes) {
}
