package nl.metafactory.aicontrol.projectaccess.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import nl.metafactory.aicontrol.projectaccess.app.ProjectAccessPolicy;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Enforces project membership on every {@code /api/projects/{projectId}/**} route. Runs after URL
 * authorisation, so the caller already holds the role the route needs; a denial reaches Spring
 * Security's access-denied handling (403). Not a Spring bean, so it is never registered as a servlet filter.
 */
public class ProjectAccessFilter extends OncePerRequestFilter {

    private static final Pattern PROJECT_ROUTE = Pattern.compile(
            "^/api/projects/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})(/.*)?$");

    private final ProjectAccessPolicy policy;

    public ProjectAccessFilter(ProjectAccessPolicy policy) {
        this.policy = policy;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<UUID> projectId = projectIdOf(request);
        if (projectId.isPresent()
                && !policy.mayAccess(SecurityContextHolder.getContext().getAuthentication(), projectId.get())) {
            throw new AccessDeniedException("No access to project " + projectId.get());
        }
        chain.doFilter(request, response);
    }

    static Optional<UUID> projectIdOf(HttpServletRequest request) {
        Matcher matcher = PROJECT_ROUTE.matcher(request.getRequestURI().substring(request.getContextPath().length()));
        return matcher.matches() ? Optional.of(UUID.fromString(matcher.group(1))) : Optional.empty();
    }
}
