package nl.metafactory.agents.runtime.registry;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Registration, heartbeat and relay over HTTP, with the real security chain and table (H2). */
@SpringBootTest(properties = "openjcockpit.agent-runtime.heartbeat-interval=1h")
@AutoConfigureMockMvc
class AgentRuntimeRegistryTest {

    static final RequestPostProcessor RUNTIME = jwt().jwt(j -> j.claim("azp", "openjcockpit-agent-runtime"));
    static final RequestPostProcessor VIEWER = jwt().authorities(new SimpleGrantedAuthority("ROLE_openjcockpit-viewer"));
    static final RequestPostProcessor ADMIN = jwt().authorities(new SimpleGrantedAuthority("ROLE_openjcockpit-admin"));

    @MockitoBean JwtDecoder tokens;
    @Autowired MockMvc mockMvc;
    @Autowired JdbcClient jdbc;
    @Autowired AgentRuntimeHeartbeat heartbeat;
    private MockWebServer runtime;

    @BeforeEach
    void start() throws Exception {
        jdbc.sql("DELETE FROM agent_runtimes").update();
        runtime = new MockWebServer();
        runtime.start();
    }

    @AfterEach
    void stop() throws Exception {
        runtime.shutdown();
    }

    private ResultActions register(String id, String name, String baseUrl, RequestPostProcessor caller) throws Exception {
        return mockMvc.perform(put("/internal/agent-runtime/v1/runtimes/" + id).with(caller)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\",\"baseUrl\":\"" + baseUrl + "\"}"));
    }

    private String url() {
        return runtime.url("").toString();
    }

    private void expectStatus(String status) throws Exception {
        mockMvc.perform(get("/api/agent-runtimes").with(VIEWER)).andExpect(jsonPath("$[0].status").value(status));
    }

    @Test
    void aRegisteredRuntimeIsListedWithoutItsInternalAddress() throws Exception {
        register("main", " Agent runtime ", url(), RUNTIME).andExpect(status().isNoContent());
        register("main", "Renamed", "http://elsewhere:1", RUNTIME).andExpect(status().isNoContent());

        mockMvc.perform(get("/api/agent-runtimes").with(VIEWER)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value("main")).andExpect(jsonPath("$[0].name").value("Renamed"))
                .andExpect(jsonPath("$[0].status").value("UP")).andExpect(jsonPath("$[0].registeredAt").isNotEmpty())
                .andExpect(jsonPath("$[0].lastHeartbeatAt").isNotEmpty()).andExpect(jsonPath("$[0].baseUrl").doesNotExist());
    }

    @Test
    void onlyARuntimeMayRegisterAndOnlyWithUsableData() throws Exception {
        register("main", "R", url(), ADMIN).andExpect(status().isForbidden());
        register("Not-A-Slug", "R", url(), RUNTIME).andExpect(status().isBadRequest());
        register("main", " ", url(), RUNTIME).andExpect(status().isBadRequest());
        register("main", "x".repeat(101), url(), RUNTIME).andExpect(status().isBadRequest());
        register("main", "R", "file:///etc", RUNTIME).andExpect(status().isBadRequest());
        mockMvc.perform(put("/internal/agent-runtime/v1/runtimes/main").with(RUNTIME)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/agent-runtimes").with(VIEWER)).andExpect(content().json("[]"));
    }

    @Test
    void aLostConnectionIsDownUntilTheRuntimeAnswersAgain() throws Exception {
        register("main", "R", url(), RUNTIME);

        runtime.enqueue(new MockResponse().setResponseCode(503));
        heartbeat.beat();
        expectStatus("DOWN");
        assertThat(runtime.takeRequest()).satisfies(request -> {
            assertThat(request.getPath()).isEqualTo("/actuator/health/readiness");
            assertThat(request.getHeader("Authorization")).isNull();
        });
        runtime.enqueue(new MockResponse().setResponseCode(200));
        heartbeat.beat();
        expectStatus("UP");
        runtime.enqueue(new MockResponse().setResponseCode(200));
        heartbeat.beat();
        expectStatus("UP");
        runtime.shutdown();
        heartbeat.beat();
        expectStatus("DOWN");
        heartbeat.beat();
        expectStatus("DOWN");
    }

    @Test
    void onlyARuntimeThatIsDownCanBeDeletedAndItMayRegisterAgain() throws Exception {
        register("main", "R", url(), RUNTIME);
        mockMvc.perform(delete("/api/agent-runtimes/main").with(VIEWER)).andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/agent-runtimes/main").with(ADMIN)).andExpect(status().isConflict());
        expectStatus("UP");

        runtime.enqueue(new MockResponse().setResponseCode(503));
        heartbeat.beat();
        mockMvc.perform(delete("/api/agent-runtimes/main").with(ADMIN)).andExpect(status().isNoContent());
        mockMvc.perform(get("/api/agent-runtimes").with(VIEWER)).andExpect(content().json("[]"));
        mockMvc.perform(delete("/api/agent-runtimes/main").with(ADMIN)).andExpect(status().isNotFound());

        register("main", "R", url(), RUNTIME).andExpect(status().isNoContent());
        expectStatus("UP");
    }

    @Test
    void relaysTheFrontendPubliclyAndTheApiWithTheUsersToken() throws Exception {
        register("main", "R", url(), RUNTIME);
        runtime.enqueue(new MockResponse().setHeader("Content-Type", "text/javascript")
                .setHeader("Cache-Control", "max-age=31536000").setBody("export {};"));
        mockMvc.perform(get("/api/agent-runtimes/main/ui/assets/app-1.js"))
                .andExpect(status().isOk()).andExpect(content().string("export {};"))
                .andExpect(header().string("Cache-Control", "max-age=31536000"));
        assertThat(runtime.takeRequest().getPath()).isEqualTo("/management-ui/assets/app-1.js");

        when(tokens.decode("user")).thenReturn(Jwt.withTokenValue("user").header("alg", "none").subject("u")
                .claim("realm_access", Map.of("roles", List.of("openjcockpit-admin"))).build());
        runtime.enqueue(new MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json")
                .setBody("{\"code\":\"DEFINITION_CHANGED\"}"));
        mockMvc.perform(put("/api/agent-runtimes/main/management/definitions/agents/a")
                        .header("Authorization", "Bearer user").contentType(MediaType.APPLICATION_JSON).content("{\"a\":1}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DEFINITION_CHANGED"));
        var request = runtime.takeRequest();
        assertThat(request.getPath()).isEqualTo("/api/management/definitions/agents/a");
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer user");
        assertThat(request.getBody().readUtf8()).isEqualTo("{\"a\":1}");

        mockMvc.perform(get("/api/agent-runtimes/nope/ui/index.html")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/agent-runtimes/main/ui/.env")).andExpect(status().isNotFound());
    }
}
