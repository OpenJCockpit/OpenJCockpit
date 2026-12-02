package nl.metafactory.aicontrol.api;

import nl.metafactory.aicontrol.model.ProjectAccountLinkDto;
import nl.metafactory.aicontrol.model.ProjectAccountLinkRequest;
import nl.metafactory.aicontrol.projectaccess.app.ProjectAccountLinkException;
import nl.metafactory.aicontrol.projectaccess.app.ProjectAccountLinkException.Code;
import nl.metafactory.aicontrol.projectaccess.app.ProjectAccountLinkService;
import nl.metafactory.common.test.UnsecuredWebMvcTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@UnsecuredWebMvcTest(ProjectAccountLinkController.class)
class ProjectAccountLinkControllerTest {

    private static final UUID PROJECT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-02T10:15:30Z");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ProjectAccountLinkService service;

    @Test
    void listsLinkedAccounts() throws Exception {
        when(service.list(PROJECT)).thenReturn(List.of(new ProjectAccountLinkDto("sub-1", "Koen", "tony", NOW)));

        mockMvc.perform(get("/api/projects/{id}/account-links", PROJECT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].accountId").value("sub-1"))
                .andExpect(jsonPath("$[0].displayName").value("Koen"))
                .andExpect(jsonPath("$[0].assignedBy").value("tony"));
    }

    @Test
    void assignsAnAccount() throws Exception {
        when(service.assign(eq(PROJECT), eq(new ProjectAccountLinkRequest("sub-1", "Koen")), anyString()))
                .thenReturn(new ProjectAccountLinkDto("sub-1", "Koen", "tony", NOW));

        mockMvc.perform(post("/api/projects/{id}/account-links", PROJECT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountId\":\"sub-1\",\"displayName\":\"Koen\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountId").value("sub-1"));
    }

    @Test
    void rejectsABlankOrWhitespaceAccountId() throws Exception {
        for (String body : List.of("{\"accountId\":\"  \"}", "{\"accountId\":\"two words\"}", "{}")) {
            mockMvc.perform(post("/api/projects/{id}/account-links", PROJECT)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        verifyNoInteractions(service);
    }

    @Test
    void mapsADuplicateLinkToConflict() throws Exception {
        when(service.assign(eq(PROJECT), any(), anyString()))
                .thenThrow(new ProjectAccountLinkException(Code.ACCOUNT_ALREADY_LINKED, "already linked"));

        mockMvc.perform(post("/api/projects/{id}/account-links", PROJECT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountId\":\"sub-1\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACCOUNT_ALREADY_LINKED"));
    }

    @Test
    void revokesAnAccount() throws Exception {
        mockMvc.perform(delete("/api/projects/{id}/account-links/{accountId}", PROJECT, "sub-1"))
                .andExpect(status().isNoContent());

        verify(service).revoke(eq(PROJECT), eq("sub-1"), anyString());
    }

    @Test
    void mapsAMissingProjectOrLinkToNotFound() throws Exception {
        doThrow(new ProjectAccountLinkException(Code.LINK_NOT_FOUND, "not linked"))
                .when(service).revoke(eq(PROJECT), eq("sub-1"), anyString());
        when(service.list(PROJECT)).thenThrow(new ProjectAccountLinkException(Code.PROJECT_NOT_FOUND, "missing"));

        mockMvc.perform(delete("/api/projects/{id}/account-links/{accountId}", PROJECT, "sub-1"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("LINK_NOT_FOUND"));
        mockMvc.perform(get("/api/projects/{id}/account-links", PROJECT))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROJECT_NOT_FOUND"));
    }
}
