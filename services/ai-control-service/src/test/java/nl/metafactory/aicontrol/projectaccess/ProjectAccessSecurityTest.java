package nl.metafactory.aicontrol.projectaccess;

import nl.metafactory.aicontrol.client.EmbabelAgentClient;
import nl.metafactory.aicontrol.model.Project;
import nl.metafactory.aicontrol.projectaccess.domain.ProjectAccountLink;
import nl.metafactory.aicontrol.projectaccess.persistence.ProjectAccountLinkRepository;
import nl.metafactory.aicontrol.repository.ProjectRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Project membership enforced through the real security filter chain, on top of the role rules. */
@SpringBootTest(webEnvironment = WebEnvironment.MOCK)
@AutoConfigureMockMvc
class ProjectAccessSecurityTest {

    private static final String VIEWER = "openjcockpit-viewer";
    private static final String OPERATOR = "openjcockpit-operator";
    private static final String ADMIN = "openjcockpit-admin";

    @Autowired MockMvc mockMvc;
    @Autowired ProjectRepository projects;
    @Autowired ProjectAccountLinkRepository links;
    @MockitoBean EmbabelAgentClient embabelAgentClient;
    @MockitoBean JwtDecoder jwtDecoder;

    private UUID linkedProject;
    private UUID otherProject;

    @BeforeEach
    void setUp() {
        linkedProject = newProject("Linked");
        otherProject = newProject("Other");
        links.save(ProjectAccountLink.assign(linkedProject, "sub-member", null, "tony", Instant.now()));
    }

    @AfterEach
    void tearDown() {
        links.deleteAll();
        projects.deleteAllById(List.of(linkedProject, otherProject));
    }

    @Test
    void linkedAccountReachesItsProject() throws Exception {
        mockMvc.perform(get("/api/projects/{id}/git-status", linkedProject).header("Authorization", bearer("member", VIEWER)))
                .andExpect(status().isOk());
    }

    @Test
    void unlinkedAccountIsForbiddenEvenWithTheRequiredRole() throws Exception {
        mockMvc.perform(get("/api/projects/{id}/git-status", otherProject).header("Authorization", bearer("member", VIEWER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/projects/{id}/git-status", linkedProject).header("Authorization", bearer("stranger", VIEWER)))
                .andExpect(status().isForbidden());
    }

    @Test
    void administratorReachesEveryProjectWithoutALink() throws Exception {
        mockMvc.perform(get("/api/projects/{id}/git-status", otherProject).header("Authorization", bearer("tony", ADMIN)))
                .andExpect(status().isOk());
    }

    @Test
    void projectListShowsOnlyLinkedProjectsToNonAdministrators() throws Exception {
        mockMvc.perform(get("/api/projects").header("Authorization", bearer("member", VIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '%s')]", linkedProject.toString()).exists())
                .andExpect(jsonPath("$[?(@.id == '%s')]", otherProject.toString()).doesNotExist());
        mockMvc.perform(get("/api/projects").header("Authorization", bearer("tony", ADMIN)))
                .andExpect(jsonPath("$[?(@.id == '%s')]", otherProject.toString()).exists());
    }

    @Test
    void workflowPreflightChecksTheProjectInTheQuery() throws Exception {
        mockMvc.perform(post("/api/agentic-workflows/preflight").param("projectId", otherProject.toString())
                        .header("Authorization", bearer("member", OPERATOR)))
                .andExpect(status().isForbidden());
    }

    @Test
    void onlyAdministratorsManageAccountLinks() throws Exception {
        String body = "{\"accountId\":\"sub-new\",\"displayName\":\"New member\"}";
        mockMvc.perform(post("/api/projects/{id}/account-links", linkedProject)
                        .header("Authorization", bearer("member", OPERATOR)).contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/projects/{id}/account-links", linkedProject)
                        .header("Authorization", bearer("member", OPERATOR)))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/projects/{id}/account-links", otherProject)
                        .header("Authorization", bearer("tony", ADMIN)).contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assignedBy").value("tony"));
        mockMvc.perform(get("/api/projects/{id}/git-status", otherProject).header("Authorization", bearer("new", VIEWER)))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/projects/{id}/account-links/{accountId}", otherProject, "sub-new")
                        .header("Authorization", bearer("tony", ADMIN)))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/projects/{id}/git-status", otherProject).header("Authorization", bearer("new", VIEWER)))
                .andExpect(status().isForbidden());
    }

    private UUID newProject(String name) {
        var project = new Project();
        project.setName(name);
        return projects.save(project).getId();
    }

    private String bearer(String user, String... realmRoles) {
        String tokenValue = user + "-" + String.join("-", realmRoles);
        Jwt jwt = Jwt.withTokenValue(tokenValue).header("alg", "none").subject("sub-" + user)
                .claim("preferred_username", user).claim("azp", "openjcockpit")
                .claim("realm_access", Map.of("roles", List.of(realmRoles)))
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
        when(jwtDecoder.decode(tokenValue)).thenReturn(jwt);
        return "Bearer " + tokenValue;
    }
}
