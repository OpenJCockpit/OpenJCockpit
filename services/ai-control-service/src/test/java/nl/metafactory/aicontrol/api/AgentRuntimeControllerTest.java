package nl.metafactory.aicontrol.api;

import nl.metafactory.aicontrol.client.EmbabelAgentClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AgentRuntimeControllerTest {

    private MockWebServer agentService;
    private EmbabelAgentClient client;
    private MockMvc mockMvc;

    @BeforeEach
    void start() throws Exception {
        agentService = new MockWebServer();
        agentService.start();
        String base = agentService.url("").toString().replaceAll("/$", "");
        client = new EmbabelAgentClient(WebClient.builder().baseUrl(base).build());
        mockMvc = MockMvcBuilders.standaloneSetup(new AgentRuntimeController(client, base)).build();
    }

    @AfterEach
    void stop() throws Exception {
        agentService.shutdown();
    }

    @Test
    void listsTheRegisteredRuntimes() throws Exception {
        agentService.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody("""
                [{"id":"main","name":"Agent runtime","status":"UP","registeredAt":"2026-12-16T10:00:00Z",
                  "lastHeartbeatAt":"2026-12-16T10:01:00Z"}]"""));
        mockMvc.perform(get("/api/agent-runtimes")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("main")).andExpect(jsonPath("$[0].status").value("UP"));
        assertThat(agentService.takeRequest().getPath()).isEqualTo("/api/agent-runtimes");
    }

    @Test
    void deletesARuntimeAndPassesOnWhyItCannot() throws Exception {
        agentService.enqueue(new MockResponse().setResponseCode(204));
        mockMvc.perform(delete("/api/agent-runtimes/main")).andExpect(status().isNoContent());
        var request = agentService.takeRequest();
        assertThat(request.getMethod() + " " + request.getPath()).isEqualTo("DELETE /api/agent-runtimes/main");

        agentService.enqueue(new MockResponse().setResponseCode(404));
        mockMvc.perform(delete("/api/agent-runtimes/main")).andExpect(status().isNotFound());
        agentService.enqueue(new MockResponse().setResponseCode(409));
        mockMvc.perform(delete("/api/agent-runtimes/main")).andExpect(status().isConflict());
        agentService.enqueue(new MockResponse().setResponseCode(500));
        mockMvc.perform(delete("/api/agent-runtimes/main")).andExpect(status().isBadGateway());
    }

    @Test
    void anUnreachableAgentServiceIsABadGateway() throws Exception {
        agentService.shutdown();
        assertThatThrownBy(() -> client.listAgentRuntimes()).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    @Test
    void relaysTheFrontendWithoutAndTheApiWithTheUsersToken() throws Exception {
        agentService.enqueue(new MockResponse().setBody("{}"));
        mockMvc.perform(get("/api/agent-runtimes/main/ui/mf-manifest.json").header("Authorization", "Bearer user"))
                .andExpect(status().isOk()).andExpect(content().string("{}"));
        var file = agentService.takeRequest();
        assertThat(file.getPath()).isEqualTo("/api/agent-runtimes/main/ui/mf-manifest.json");
        assertThat(file.getHeader("Authorization")).isNull();

        agentService.enqueue(new MockResponse().setResponseCode(409));
        mockMvc.perform(put("/api/agent-runtimes/main/management/definitions/agents/a").header("Authorization", "Bearer user")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isConflict());
        var change = agentService.takeRequest();
        assertThat(change.getHeader("Authorization")).isEqualTo("Bearer user");
        assertThat(change.getBody().readUtf8()).isEqualTo("{}");

        mockMvc.perform(get("/api/agent-runtimes/main/ui/.env")).andExpect(status().isNotFound());
    }
}
