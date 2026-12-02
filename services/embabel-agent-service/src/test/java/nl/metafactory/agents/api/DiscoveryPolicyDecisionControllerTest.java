package nl.metafactory.agents.api;

import nl.metafactory.agents.policy.PolicyDecisionService;
import nl.metafactory.agents.policy.model.PolicyDecision;
import nl.metafactory.agents.policy.model.PolicyDecisionContext;
import nl.metafactory.common.policy.DiscoveryDecisionRequest;
import nl.metafactory.common.policy.DiscoveryDecisionResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DiscoveryPolicyDecisionControllerTest {

    private final PolicyDecisionService policies = mock(PolicyDecisionService.class);
    private final DiscoveryPolicyDecisionController controller = new DiscoveryPolicyDecisionController(policies);

    private static JwtAuthenticationToken caller(String... authorities) {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").claim("preferred_username", "alice")
                .subject("sub-1").build();
        return new JwtAuthenticationToken(jwt, java.util.Arrays.stream(authorities).map(SimpleGrantedAuthority::new)
                .toList());
    }

    @Test
    void decidesWithTheCallersNameAndOpenJCockpitRoles() {
        JwtAuthenticationToken caller = caller("ROLE_openjcockpit-operator", "ROLE_openjcockpit-viewer",
                "ROLE_offline_access", "SCOPE_profile");
        SecurityContextHolder.getContext().setAuthentication(caller);
        try {
            when(policies.canPerformDiscoveryAction(eq("discovery.spec.approve"), any())).thenReturn(
                    new PolicyDecision(false, "too few criteria", false, "medium", List.of(), null, null, null,
                            Instant.now(), false, null));

            DiscoveryDecisionResult result = controller.decide(new DiscoveryDecisionRequest("discovery.spec.approve",
                    "p-1", "Project", null, Map.of("acceptanceCriteriaCount", 1)), caller);

            assertThat(result).isEqualTo(new DiscoveryDecisionResult(false, "too few criteria", false));
            ArgumentCaptor<PolicyDecisionContext> context = ArgumentCaptor.forClass(PolicyDecisionContext.class);
            verify(policies).canPerformDiscoveryAction(eq("discovery.spec.approve"), context.capture());
            assertThat(context.getValue().userId()).isEqualTo("alice");
            assertThat(context.getValue().userRole()).isEqualTo("openjcockpit-operator");
            assertThat(context.getValue().projectId()).isEqualTo("p-1");
            assertThat(context.getValue().triggerSource()).isEqualTo("controltower");
            assertThat(context.getValue().additionalAttributes())
                    .containsEntry("acceptanceCriteriaCount", 1)
                    .containsEntry("userRoles", List.of("openjcockpit-operator", "openjcockpit-viewer"));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void callerWithoutRolesOrAttributesIsStillDecided() {
        when(policies.canPerformDiscoveryAction(eq("discovery.queue.dispatch"), any())).thenReturn(
                PolicyDecision.opaDisabled("OPA is disabled", Instant.now()));

        DiscoveryDecisionResult result = controller.decide(
                new DiscoveryDecisionRequest("discovery.queue.dispatch", "p-1", null, "wf-1", null), null);

        assertThat(result.allowed()).isTrue();
        ArgumentCaptor<PolicyDecisionContext> context = ArgumentCaptor.forClass(PolicyDecisionContext.class);
        verify(policies).canPerformDiscoveryAction(eq("discovery.queue.dispatch"), context.capture());
        assertThat(context.getValue().userRole()).isNull();
        assertThat(context.getValue().workflowId()).isEqualTo("wf-1");
        assertThat(context.getValue().additionalAttributes()).containsEntry("userRoles", List.of());
    }

    @Test
    void unknownOrMissingActionIsABadRequest() {
        assertThatThrownBy(() -> controller.decide(
                new DiscoveryDecisionRequest("workflow.start", "p-1", null, null, Map.of()), caller()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> controller.decide(null, caller()))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(policies);
    }
}
