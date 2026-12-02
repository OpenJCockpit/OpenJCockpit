package nl.metafactory.aicontrol.projectaccess.web;

import jakarta.servlet.FilterChain;
import nl.metafactory.aicontrol.projectaccess.app.ProjectAccessPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ProjectAccessFilterTest {

    private static final UUID PROJECT = UUID.fromString("3f2b8c1e-5d4a-4b6f-9e2d-1a7c8b9d0e1f");

    private final ProjectAccessPolicy policy = mock(ProjectAccessPolicy.class);
    private final ProjectAccessFilter filter = new ProjectAccessFilter(policy);
    private final FilterChain chain = mock(FilterChain.class);
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @ParameterizedTest
    @ValueSource(strings = {"", "/git-status", "/spec-queue/items/abc/retry", "/account-links"})
    void deniesProjectRoutesTheCallerIsNotLinkedTo(String suffix) throws Exception {
        var request = request("/api/projects/" + PROJECT + suffix);

        assertThatThrownBy(() -> filter.doFilter(request, response, chain))
                .isInstanceOf(AccessDeniedException.class);
        verify(policy).mayAccess(any(), eq(PROJECT));
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void passesProjectRoutesTheCallerMayAccess() throws Exception {
        when(policy.mayAccess(any(), eq(PROJECT))).thenReturn(true);
        var request = request("/api/projects/" + PROJECT + "/spec-queue");

        filter.doFilter(request, response, chain);

        verify(policy).mayAccess(any(), eq(PROJECT));
        verify(chain).doFilter(request, response);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/projects", "/api/projects/all", "/api/projects/git-check", "/api/projects/not-a-uuid/x",
            "/api/workflows/3f2b8c1e-5d4a-4b6f-9e2d-1a7c8b9d0e1f", "/api/projectsX/3f2b8c1e-5d4a-4b6f-9e2d-1a7c8b9d0e1f"})
    void leavesOtherRoutesAlone(String uri) throws Exception {
        var request = request(uri);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
        verifyNoInteractions(policy);
    }

    @Test
    void readsTheProjectIdBehindTheContextPath() {
        var request = request("/ctx/api/projects/" + PROJECT + "/git-status");
        request.setContextPath("/ctx");

        assertThat(ProjectAccessFilter.projectIdOf(request)).contains(PROJECT);
    }

    private static MockHttpServletRequest request(String uri) {
        return new MockHttpServletRequest("GET", uri);
    }
}
