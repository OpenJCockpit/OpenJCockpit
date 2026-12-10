package nl.metafactory.agents.security;

import nl.metafactory.agents.config.SecurityConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class SpecQueueOnBehalfOfTest {

    private final JwtCurrentUserProvider provider = new JwtCurrentUserProvider();

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private static Jwt runnerJwt(String obo, String oboUsername) {
        var builder = Jwt.withTokenValue("token").header("alg", "HS256")
                .claim("sub", "spec-queue-runner").claim("preferred_username", "spec-queue-runner")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60));
        if (obo != null) builder.claim(SpecQueueOnBehalfOf.SUBJECT_CLAIM, obo);
        if (oboUsername != null) builder.claim(SpecQueueOnBehalfOf.USERNAME_CLAIM, oboUsername);
        return builder.build();
    }

    private static void authenticate(Jwt jwt, String authority) {
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority(authority))));
    }

    @Test
    void aRunnerTokenNamingAUserIsOnBehalfOfThatUser() {
        authenticate(runnerJwt("sub-tony", "tony"), SecurityConfig.SPEC_QUEUE_RUNNER);

        assertThat(SpecQueueOnBehalfOf.current()).contains(new SpecQueueOnBehalfOf.User("sub-tony", "tony"));
        assertThat(provider.currentUsername()).contains("tony");
    }

    @Test
    void withoutUsernameTheSubjectNamesTheUser() {
        authenticate(runnerJwt("sub-tony", " "), SecurityConfig.SPEC_QUEUE_RUNNER);

        assertThat(SpecQueueOnBehalfOf.current()).contains(new SpecQueueOnBehalfOf.User("sub-tony", "sub-tony"));
    }

    @Test
    void aRunnerTokenWithoutUserIsTheRunnerItself() {
        authenticate(runnerJwt(null, "tony"), SecurityConfig.SPEC_QUEUE_RUNNER);

        assertThat(SpecQueueOnBehalfOf.current()).isEmpty();
        assertThat(provider.currentUsername()).contains("spec-queue-runner");
    }

    @Test
    void theClaimsAreIgnoredOnAnyOtherToken() {
        authenticate(runnerJwt("sub-tony", "tony"), "ROLE_openjcockpit-operator");

        assertThat(SpecQueueOnBehalfOf.current()).isEmpty();
        assertThat(provider.currentUsername()).contains("spec-queue-runner");
    }

    @Test
    void anUnauthenticatedOrNonJwtCallerHasNoOnBehalfOfUser() {
        assertThat(SpecQueueOnBehalfOf.current()).isEmpty();
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("someone", "pw"));
        assertThat(SpecQueueOnBehalfOf.current()).isEqualTo(Optional.empty());
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(runnerJwt("sub-tony", "tony"), null));
        assertThat(SpecQueueOnBehalfOf.current()).isEmpty();
    }
}
