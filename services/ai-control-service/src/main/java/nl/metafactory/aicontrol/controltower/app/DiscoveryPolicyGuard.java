package nl.metafactory.aicontrol.controltower.app;

import nl.metafactory.aicontrol.client.EmbabelAgentClient;
import nl.metafactory.common.policy.DiscoveryDecisionRequest;
import nl.metafactory.common.policy.DiscoveryDecisionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/**
 * Policy enforcement point for the governed ControlTower steps. The decision is made by the platform's policy
 * decision point (embabel-agent-service with OPA, its fail mode and audit trail); this guard fails closed when
 * that cannot be asked.
 */
@Component
public class DiscoveryPolicyGuard {

    public static final String APPROVE = "discovery.spec.approve";
    public static final String DISPATCH = "discovery.queue.dispatch";

    private static final Logger AUDIT = LoggerFactory.getLogger("openjcockpit.audit");

    private final EmbabelAgentClient client;

    public DiscoveryPolicyGuard(EmbabelAgentClient client) {
        this.client = client;
    }

    /** @throws ControlTowerException POLICY_DENIED, or EMBABEL_UNAVAILABLE when no decision could be obtained */
    public void check(String action, UUID projectId, String projectName, String workflowId,
                      Map<String, Object> attributes) {
        DiscoveryDecisionResult result;
        try {
            result = client.decideDiscoveryPolicy(new DiscoveryDecisionRequest(action, projectId.toString(),
                    projectName, workflowId, attributes));
        } catch (RuntimeException e) {
            throw new ControlTowerException(ControlTowerException.Code.EMBABEL_UNAVAILABLE,
                    "The policy decision for " + action + " could not be obtained, so it is denied", e);
        }
        if (result == null || !result.allowed()) {
            String reason = result == null || result.reason() == null || result.reason().isBlank()
                    ? "Denied by policy" : result.reason();
            AUDIT.warn("AUDIT controltower-policy-denied action={} project={} reason={}", action, projectId, reason);
            throw new ControlTowerException(ControlTowerException.Code.POLICY_DENIED, "Denied by policy: " + reason);
        }
    }
}
