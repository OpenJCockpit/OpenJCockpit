package nl.metafactory.aicontrol.projectaccess.app;

import nl.metafactory.aicontrol.projectaccess.persistence.ProjectAccountLinkRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ProjectAccessPolicyTest {

    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID OTHER_PROJECT = UUID.randomUUID();

    private final ProjectAccountLinkRepository links = mock(ProjectAccountLinkRepository.class);
    private final ProjectAccessPolicy policy = new ProjectAccessPolicy(links);

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void administratorMayAccessEveryProjectWithoutALink() {
        Authentication admin = caller("admin-sub", "ROLE_openjcockpit-admin");

        assertThat(policy.mayAccess(admin, PROJECT)).isTrue();
        assertThat(policy.scopeOf(admin)).isEqualTo(ProjectAccessScope.unrestricted());
        verifyNoInteractions(links);
    }

    @Test
    void linkedAccountMayAccessItsProject() {
        when(links.existsByProjectIdAndAccountId(PROJECT, "member-sub")).thenReturn(true);

        assertThat(policy.mayAccess(caller("member-sub", "ROLE_openjcockpit-operator"), PROJECT)).isTrue();
    }

    @Test
    void unlinkedAccountMayNotAccessTheProject() {
        assertThat(policy.mayAccess(caller("stranger-sub", "ROLE_openjcockpit-operator"), PROJECT)).isFalse();
    }

    @Test
    void nonAdministratorScopeHoldsOnlyLinkedProjects() {
        when(links.findProjectIdsByAccountId("member-sub")).thenReturn(Set.of(PROJECT));

        ProjectAccessScope scope = policy.scopeOf(caller("member-sub", "ROLE_openjcockpit-viewer"));

        assertThat(scope.includes(PROJECT)).isTrue();
        assertThat(scope.includes(OTHER_PROJECT)).isFalse();
    }

    @Test
    void callerWithoutJwtSubjectReachesNoProject() {
        Authentication noJwt = new TestingAuthenticationToken("someone", null, "ROLE_openjcockpit-operator");

        assertThat(policy.mayAccess(noJwt, PROJECT)).isFalse();
        assertThat(policy.scopeOf(noJwt).includes(PROJECT)).isFalse();
        assertThat(policy.mayAccess(null, PROJECT)).isFalse();
        verifyNoInteractions(links);
    }

    @Test
    void requireAccessRejectsAnUnlinkedCurrentCaller() {
        SecurityContextHolder.getContext().setAuthentication(caller("stranger-sub", "ROLE_openjcockpit-operator"));

        assertThatThrownBy(() -> policy.requireAccess(PROJECT)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void requireAccessAcceptsALinkedCurrentCallerAndRequestsWithoutProject() {
        when(links.existsByProjectIdAndAccountId(PROJECT, "member-sub")).thenReturn(true);
        SecurityContextHolder.getContext().setAuthentication(caller("member-sub", "ROLE_openjcockpit-operator"));

        assertThatCode(() -> policy.requireAccess(PROJECT)).doesNotThrowAnyException();
        assertThatCode(() -> policy.requireAccess(null)).doesNotThrowAnyException();
    }

    @Test
    void currentScopeReadsTheSecurityContext() {
        SecurityContextHolder.getContext().setAuthentication(caller("admin-sub", "ROLE_openjcockpit-admin"));

        assertThat(policy.currentScope()).isEqualTo(ProjectAccessScope.unrestricted());
    }

    private static Authentication caller(String subject, String... authorities) {
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none").subject(subject)
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
        return new JwtAuthenticationToken(jwt, AuthorityUtils.createAuthorityList(authorities));
    }
}
