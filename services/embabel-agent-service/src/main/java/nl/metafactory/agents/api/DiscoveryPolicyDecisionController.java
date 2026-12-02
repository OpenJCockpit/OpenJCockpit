package nl.metafactory.agents.api;

import nl.metafactory.agents.policy.PolicyDecisionService;
import nl.metafactory.agents.policy.model.PolicyDecision;
import nl.metafactory.agents.policy.model.PolicyDecisionContext;
import nl.metafactory.common.policy.DiscoveryDecisionRequest;
import nl.metafactory.common.policy.DiscoveryDecisionResult;
import nl.metafactory.common.security.CurrentUser;
import nl.metafactory.common.security.OpenJCockpitRoles;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Policy decisions for ControlTower (discovery) steps that ai-control-service performs: approving a generated
 * spec and dispatching ready specs to the spec queue. Decided with the platform's OPA settings, fail mode and
 * audit trail, like every other policy decision. The user and roles come from the caller's token.
 */
@RestController
@RequestMapping("/api/policy-decisions")
public class DiscoveryPolicyDecisionController {

    private static final String ROLE_PREFIX = "ROLE_";

    private final PolicyDecisionService policies;

    public DiscoveryPolicyDecisionController(PolicyDecisionService policies) {
        this.policies = policies;
    }

    @PostMapping("/discovery")
    public DiscoveryDecisionResult decide(@RequestBody DiscoveryDecisionRequest request, Authentication caller) {
        if (request == null || !PolicyDecisionService.DISCOVERY_ACTIONS.contains(request.action())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "action must be one of " + PolicyDecisionService.DISCOVERY_ACTIONS.stream().sorted().toList());
        }
        List<String> roles = roles(caller);
        Map<String, Object> attributes = new LinkedHashMap<>();
        if (request.attributes() != null) {
            attributes.putAll(request.attributes());
        }
        attributes.put("userRoles", roles);
        PolicyDecisionContext context = new PolicyDecisionContext(request.workflowId(), null, request.projectId(),
                request.projectName(), null, null, null, "controltower", null, null, null, null, null, null, null,
                null, request.action(), CurrentUser.username(), roles.isEmpty() ? null : roles.getFirst(), null, null,
                null, null, null, Instant.now(), attributes);
        PolicyDecision decision = policies.canPerformDiscoveryAction(request.action(), context);
        return new DiscoveryDecisionResult(decision.allowed(), decision.reason(), decision.policyUnavailable());
    }

    /** The caller's OpenJCockpit roles, most privileged first. */
    private static List<String> roles(Authentication caller) {
        if (caller == null) {
            return List.of();
        }
        List<String> granted = caller.getAuthorities().stream().map(GrantedAuthority::getAuthority)
                .filter(authority -> authority.startsWith(ROLE_PREFIX))
                .map(authority -> authority.substring(ROLE_PREFIX.length())).toList();
        return OpenJCockpitRoles.ALL.stream().filter(granted::contains).toList();
    }
}
