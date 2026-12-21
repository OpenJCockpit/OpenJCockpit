package nl.metafactory.common.agentdefinition;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LiteLlmHttpClientTest {

    MockWebServer server;
    LiteLlmHttpClient client;

    @BeforeEach
    void start() throws Exception {
        server = new MockWebServer();
        server.start();
        client = new LiteLlmHttpClient(server.url("/").toString(), "sk-test-key", Duration.ofSeconds(1),
                Duration.ofMillis(300));
    }

    @AfterEach
    void stop() throws Exception {
        server.shutdown();
    }

    @Test
    void successSendsTheKeyInItsOwnHeaderAndParsesJson() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"agent_id\":\"a1\"}").addHeader("Content-Type", "application/json"));
        var r = client.get("/v1/agents/{id}", "a1");
        assertThat(r.status()).isEqualTo(SourceStatus.FOUND);
        assertThat(r.body().get("agent_id").asString()).isEqualTo("a1");
        var request = server.takeRequest(1, TimeUnit.SECONDS);
        assertThat(request.getHeader("x-litellm-api-key")).isEqualTo("Bearer sk-test-key");
        assertThat(request.getHeader("Authorization")).isNull();
        assertThat(request.getPath()).isEqualTo("/v1/agents/a1");
    }

    @Test
    void sendsNoKeyToAnAgentRuntime() throws Exception {
        server.enqueue(new MockResponse().setBody("[]"));
        LiteLlmHttpClient.withoutKey(server.url("/").toString(), Duration.ofSeconds(1), Duration.ofMillis(300),
                () -> java.util.Optional.of("Bearer kc-1")).get("/a2a");
        var request = server.takeRequest(1, TimeUnit.SECONDS);
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer kc-1");
        assertThat(request.getHeader("x-litellm-api-key")).isNull();
    }

    @Test
    void sendsTheKeycloakTokenInAuthorizationResolvedPerRequest() throws Exception {
        var tokens = new java.util.ArrayDeque<>(java.util.List.of("Bearer kc-1", "Bearer kc-2"));
        var withToken = new LiteLlmHttpClient(server.url("/").toString(), "sk-test-key", Duration.ofSeconds(1),
                Duration.ofMillis(300), () -> java.util.Optional.of(tokens.removeFirst()));
        server.enqueue(new MockResponse().setBody("[]"));
        server.enqueue(new MockResponse().setBody("{}"));

        withToken.get("/v1/agents");
        withToken.post("/a2a/x", java.util.Map.of(), java.util.Map.of("x-a2a-x-authorization", "Bearer user"));

        var get = server.takeRequest(1, TimeUnit.SECONDS);
        assertThat(get.getHeader("x-litellm-api-key")).isEqualTo("Bearer sk-test-key");
        assertThat(get.getHeader("Authorization")).isEqualTo("Bearer kc-1");
        var post = server.takeRequest(1, TimeUnit.SECONDS);
        assertThat(post.getHeader("Authorization")).isEqualTo("Bearer kc-2");
        assertThat(post.getHeader("x-a2a-x-authorization")).isEqualTo("Bearer user");
    }

    @Test
    void aFailingKeycloakTokenIsUnavailableWithoutCallingLiteLlm() {
        var noToken = new LiteLlmHttpClient(server.url("/").toString(), "sk-test-key", Duration.ofSeconds(1),
                Duration.ofMillis(300), () -> {
                    throw new IllegalStateException("token endpoint down");
                });

        var get = noToken.get("/v1/agents");
        var post = noToken.post("/a2a/x", java.util.Map.of());

        assertThat(get.status()).isEqualTo(SourceStatus.UNAVAILABLE);
        assertThat(get.reason()).isEqualTo("Keycloak token unavailable");
        assertThat(post.status()).isEqualTo(SourceStatus.UNAVAILABLE);
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void postSendsJsonBodyAndExtraHeaders() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"effective_guardrails\":[]}"));
        server.enqueue(new MockResponse().setBody("{}"));

        assertThat(client.post("/policies/resolve", java.util.Map.of("model", "agent-chat")).status())
                .isEqualTo(SourceStatus.FOUND);
        var request = server.takeRequest(1, TimeUnit.SECONDS);
        assertThat(request.getMethod()).isEqualTo("POST");
        assertThat(request.getBody().readUtf8()).isEqualTo("{\"model\":\"agent-chat\"}");

        client.post("/a2a/x", java.util.Map.of(), java.util.Map.of("x-extra", "v"));
        assertThat(server.takeRequest(1, TimeUnit.SECONDS).getHeader("x-extra")).isEqualTo("v");
    }

    @Test
    void pathVariablesAreEncodedNotInterpreted() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(404));
        client.get("/v1/agents/{id}", "../key/info");
        assertThat(server.takeRequest(1, TimeUnit.SECONDS).getPath()).isEqualTo("/v1/agents/..%2Fkey%2Finfo");
    }

    @Test
    void classifiesAuthFailures() {
        server.enqueue(new MockResponse().setResponseCode(401));
        server.enqueue(new MockResponse().setResponseCode(403));
        assertThat(client.get("/v1/agents").status()).isEqualTo(SourceStatus.UNAUTHORIZED);
        assertThat(client.get("/v1/agents").status()).isEqualTo(SourceStatus.UNAUTHORIZED);
    }

    @Test
    void classifiesNotFoundServerErrorAndGarbage() {
        server.enqueue(new MockResponse().setResponseCode(404));
        server.enqueue(new MockResponse().setResponseCode(503));
        server.enqueue(new MockResponse().setBody("<html>not json"));
        assertThat(client.get("/v1/agents/x").status()).isEqualTo(SourceStatus.NOT_FOUND);
        assertThat(client.get("/v1/agents/x").status()).isEqualTo(SourceStatus.UNAVAILABLE);
        assertThat(client.get("/v1/agents/x").status()).isEqualTo(SourceStatus.INVALID);
    }

    @Test
    void readTimeoutIsUnavailable() {
        server.enqueue(new MockResponse().setBody("{}").setHeadersDelay(2, TimeUnit.SECONDS));
        long start = System.nanoTime();
        assertThat(client.get("/v1/agents").status()).isEqualTo(SourceStatus.UNAVAILABLE);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void connectionDropIsUnavailable() {
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START));
        assertThat(client.get("/v1/agents").status()).isEqualTo(SourceStatus.UNAVAILABLE);
    }

    @Test
    void redirectsAreNotFollowed() {
        server.enqueue(new MockResponse().setResponseCode(302).addHeader("Location", "http://evil.example/"));
        assertThat(client.get("/v1/agents").status()).isNotEqualTo(SourceStatus.FOUND);
    }

    @Test
    void apiKeyIsMandatory() {
        assertThatThrownBy(() -> new LiteLlmHttpClient("http://x", " ", Duration.ofSeconds(1), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void classifiesRejectedOversizedAndOtherFailedResponses() {
        server.enqueue(new MockResponse().setResponseCode(400));
        server.enqueue(new MockResponse().setResponseCode(422));
        server.enqueue(new MockResponse().setBody("[" + "1,".repeat(LiteLlmHttpClient.MAX_BODY_BYTES / 2) + "1]"));

        assertThat(client.get("/v1/agents").reason()).isEqualTo("HTTP 400");
        assertThat(client.get("/v1/agents").reason()).isEqualTo("HTTP 422");
        assertThat(client.get("/v1/agents").reason()).isEqualTo("response too large");
        var other = client.exchange("/v1/agents", () -> {
            throw new org.springframework.web.client.RestClientException("conversion failed");
        });
        assertThat(other.status()).isEqualTo(SourceStatus.UNAVAILABLE);
        assertThat(other.reason()).isEqualTo("RestClientException");
    }
}
