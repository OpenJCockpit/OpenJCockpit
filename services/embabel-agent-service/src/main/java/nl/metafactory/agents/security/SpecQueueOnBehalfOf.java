package nl.metafactory.agents.security;

import nl.metafactory.agents.config.SecurityConfig;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Optional;

/**
 * The user a spec-queue runner call is made for: the user who queued the item. ai-control-service puts that
 * user's {@code sub} and username in the runner token it signs with the shared runner secret. The claims are
 * honoured only on an authenticated runner token (authority {@link SecurityConfig#SPEC_QUEUE_RUNNER}); on any
 * other token they are ignored, so a user can never claim to act for someone else.
 */
public final class SpecQueueOnBehalfOf {

    /** Must match ai-control-service's {@code RunnerTokenIssuer.ON_BEHALF_OF_SUBJECT_CLAIM}. */
    public static final String SUBJECT_CLAIM = "on_behalf_of_sub";

    /** Must match ai-control-service's {@code RunnerTokenIssuer.ON_BEHALF_OF_USERNAME_CLAIM}. */
    public static final String USERNAME_CLAIM = "on_behalf_of_username";

    /** The user a runner call acts for; {@code username} falls back to the subject. */
    public record User(String subject, String username) {
    }

    private SpecQueueOnBehalfOf() {
    }

    /** The on-behalf-of user of the current request; empty unless the caller is the runner and names one. */
    public static Optional<User> current() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || !(auth.getPrincipal() instanceof Jwt jwt)) {
            return Optional.empty();
        }
        boolean runner = auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(SecurityConfig.SPEC_QUEUE_RUNNER::equals);
        if (!runner) {
            return Optional.empty();
        }
        String subject = jwt.getClaimAsString(SUBJECT_CLAIM);
        if (subject == null || subject.isBlank()) {
            return Optional.empty();
        }
        String username = jwt.getClaimAsString(USERNAME_CLAIM);
        return Optional.of(new User(subject, username == null || username.isBlank() ? subject : username));
    }
}
