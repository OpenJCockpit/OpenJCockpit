package nl.metafactory.aicontrol.projectaccess.app;

import nl.metafactory.aicontrol.projectaccess.persistence.ProjectAccountLinkRepository;
import nl.metafactory.common.security.OpenJCockpitRoles;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;
import java.util.UUID;

/**
 * Decides which projects a caller may access. Administrators reach every project; any other caller
 * reaches only the projects its IAM account (the token {@code sub}) is linked to.
 */
@Component
@Transactional(readOnly = true)
public class ProjectAccessPolicy {

    private static final String ADMIN_AUTHORITY = OpenJCockpitRoles.authority(OpenJCockpitRoles.ADMIN);

    private final ProjectAccountLinkRepository links;

    public ProjectAccessPolicy(ProjectAccountLinkRepository links) {
        this.links = links;
    }

    public boolean mayAccess(Authentication caller, UUID projectId) {
        if (isAdministrator(caller)) {
            return true;
        }
        String accountId = accountIdOf(caller);
        return accountId != null && links.existsByProjectIdAndAccountId(projectId, accountId);
    }

    public ProjectAccessScope scopeOf(Authentication caller) {
        if (isAdministrator(caller)) {
            return ProjectAccessScope.unrestricted();
        }
        String accountId = accountIdOf(caller);
        return ProjectAccessScope.limitedTo(accountId == null ? Set.of() : links.findProjectIdsByAccountId(accountId));
    }

    public ProjectAccessScope currentScope() {
        return scopeOf(currentCaller());
    }

    public void requireAccess(UUID projectId) {
        if (projectId != null && !mayAccess(currentCaller(), projectId)) {
            throw new AccessDeniedException("No access to project " + projectId);
        }
    }

    private static Authentication currentCaller() {
        return SecurityContextHolder.getContext().getAuthentication();
    }

    private static boolean isAdministrator(Authentication caller) {
        return caller != null && caller.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(ADMIN_AUTHORITY::equals);
    }

    private static String accountIdOf(Authentication caller) {
        if (caller != null && caller.getPrincipal() instanceof Jwt jwt) {
            String subject = jwt.getSubject();
            return subject == null || subject.isBlank() ? null : subject;
        }
        return null;
    }
}
