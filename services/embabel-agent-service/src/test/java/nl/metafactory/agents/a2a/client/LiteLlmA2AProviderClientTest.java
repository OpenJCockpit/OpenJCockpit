package nl.metafactory.agents.a2a.client;

import nl.metafactory.agents.a2a.client.A2AProviderClient.Status;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Contract tests against LiteLLM v1.101.2-shaped responses; one client covers list, card and message/send. */
class LiteLlmA2AProviderClientTest {

    MockWebServer server;
    LiteLlmA2AProviderClient client;

    static A2AProvidersProperties.Provider config(String baseUrl, String key) {
        var p = new A2AProvidersProperties.Provider();
        p.setType("litellm");
        p.setName("LiteLLM");
        p.setBaseUrl(baseUrl);
        p.setPublicUrl("http://localhost:4100/");
        p.setApiKey(key);
        return p;
    }

    @BeforeEach
    void start() throws Exception {
        server = new MockWebServer();
        server.start();
        client = new LiteLlmA2AProviderClient(config(server.url("/").toString(), "sk-a2a"));
    }

    @AfterEach
    void stop() throws Exception {
        server.shutdown();
    }

    @Test
    void listsRegistryAgentsWithPublicGatewayUrls() throws Exception {
        server.enqueue(new MockResponse().setBody(Files.readString(Path.of("src/test/resources/litellm/v1-agents-list.json"))));
        var listing = client.listAgents();

        assertThat(listing.status()).isEqualTo(Status.OK);
        assertThat(listing.agents()).extracting(A2AProviderClient.Agent::name).containsExactly("customer-support", "billing");
        var first = listing.agents().getFirst();
        assertThat(first.url()).isEqualTo("http://localhost:4100/a2a/customer-support");
        assertThat(first.cardUrl()).isEqualTo("http://localhost:4100/a2a/customer-support/.well-known/agent-card.json");
        assertThat(first.backendUrl()).isEqualTo("http://embabel-agent-service:8081/a2a/customer-support");
        assertThat(first.skills()).containsExactly("Customer support");
        var request = server.takeRequest();
        assertThat(request.getPath()).isEqualTo("/v1/agents");
        assertThat(request.getHeader("x-litellm-api-key")).isEqualTo("Bearer sk-a2a");
        assertThat(request.getHeader("Authorization")).isNull();   // no caller identity configured
    }

    @Test
    void sendsTheCallerIdentitysKeycloakTokenInAuthorizationAndTheKeyInItsOwnHeader() throws Exception {
        try (var keycloak = new MockWebServer()) {
            keycloak.enqueue(new MockResponse().setBody("{\"access_token\":\"kc-1\",\"expires_in\":300}"));
            var provider = config(server.url("/").toString(), "sk-a2a");
            provider.getCallerAuth().setTokenUrl(keycloak.url("/token").toString());
            provider.getCallerAuth().setClientId("openjcockpit-a2a");
            provider.getCallerAuth().setClientSecret("s3cret");
            var withIdentity = new LiteLlmA2AProviderClient(provider);

            server.enqueue(new MockResponse().setBody("[]"));
            server.enqueue(new MockResponse().setBody("""
                    {"jsonrpc":"2.0","id":"1","result":{"kind":"message","role":"agent","messageId":"m",
                     "parts":[{"kind":"text","text":"ok"}]}}"""));
            assertThat(withIdentity.listAgents().status()).isEqualTo(Status.OK);
            assertThat(withIdentity.sendMessage("business-analyst", "hi", "Bearer jwt-123").status()).isEqualTo(Status.OK);

            for (int i = 0; i < 2; i++) {
                var request = server.takeRequest(1, TimeUnit.SECONDS);
                assertThat(request.getHeader("x-litellm-api-key")).isEqualTo("Bearer sk-a2a");
                assertThat(request.getHeader("Authorization")).isEqualTo("Bearer kc-1");
            }
            // The token is cached: one token request for both calls.
            assertThat(keycloak.getRequestCount()).isEqualTo(1);
        }
    }

    @Test
    void withoutAKeycloakTokenLiteLlmIsNotCalled() {
        var provider = config(server.url("/").toString(), "sk-a2a");
        provider.getCallerAuth().setTokenUrl("http://127.0.0.1:1/token");   // nothing listens there
        provider.getCallerAuth().setClientId("openjcockpit-a2a");
        provider.getCallerAuth().setClientSecret("s3cret");

        var listing = new LiteLlmA2AProviderClient(provider).listAgents();

        assertThat(listing.status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(listing.reason()).isEqualTo("Keycloak token unavailable");
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void incompleteCardsAreSkippedAndFailuresClassified() {
        server.enqueue(new MockResponse().setBody("[{\"agent_id\":\"1\",\"agent_name\":\"x\",\"agent_card_params\":{}}]"));
        assertThat(client.listAgents().skippedInvalid()).isEqualTo(1);
        server.enqueue(new MockResponse().setResponseCode(401));
        assertThat(client.listAgents().status()).isEqualTo(Status.UNAUTHORIZED);
        server.enqueue(new MockResponse().setResponseCode(503));
        assertThat(client.listAgents().status()).isEqualTo(Status.UNAVAILABLE);
    }

    @Test
    void fetchesTheHostedCardAndRewritesItsUrl() throws Exception {
        server.enqueue(new MockResponse().setBody("""
                {"protocolVersion":"0.3.0","name":"qa-engineer","url":"http://litellm:4000/a2a/qa-engineer",
                 "supportedInterfaces":[{"url":"http://litellm:4000/a2a/qa-engineer"}]}"""));
        var card = client.agentCard("qa-engineer");

        assertThat(card.status()).isEqualTo(Status.OK);
        assertThat(card.card().get("url").asString()).isEqualTo("http://localhost:4100/a2a/qa-engineer");
        assertThat(card.card().get("supportedInterfaces").get(0).get("url").asString())
                .isEqualTo("http://localhost:4100/a2a/qa-engineer");
        assertThat(server.takeRequest().getPath()).isEqualTo("/a2a/qa-engineer/.well-known/agent-card.json");
        assertThat(client.agentCard("../key/info").status()).isEqualTo(Status.NOT_FOUND);
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void sendsMessageAndForwardsTheCallerJwtTheLiteLlmWay() throws Exception {
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","result":{"kind":"message","role":"agent","messageId":"m",
                 "parts":[{"kind":"text","text":"REQ-001 Reset password"}]}}"""));
        var result = client.sendMessage("business-analyst", "Write requirements", "Bearer jwt-123");

        assertThat(result.status()).isEqualTo(Status.OK);
        assertThat(result.text()).isEqualTo("REQ-001 Reset password");
        var request = server.takeRequest(1, TimeUnit.SECONDS);
        assertThat(request.getPath()).isEqualTo("/a2a/business-analyst");
        assertThat(request.getHeader("x-litellm-api-key")).isEqualTo("Bearer sk-a2a");
        assertThat(request.getHeader("x-a2a-business-analyst-authorization")).isEqualTo("Bearer jwt-123");
        assertThat(request.getBody().readUtf8()).contains("\"method\":\"message/send\"", "\"role\":\"user\"",
                "\"text\":\"Write requirements\"");
    }

    @Test
    void forwardsHeadersToTheAgentTheLiteLlmWayAndRejectsUnsafeOnes() throws Exception {
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","result":{"kind":"message","role":"agent","messageId":"m",
                 "parts":[{"kind":"text","text":"ok"}]}}"""));
        var result = client.sendMessage("software-developer", "go", null,
                java.util.Map.of("x-openjcockpit-workflow-run", "run-7"));

        assertThat(result.status()).isEqualTo(Status.OK);
        var request = server.takeRequest(1, TimeUnit.SECONDS);
        assertThat(request.getHeader("x-a2a-software-developer-x-openjcockpit-workflow-run")).isEqualTo("run-7");
        assertThat(client.sendMessage("software-developer", "go", null, java.util.Map.of("authorization", "x")).status())
                .isEqualTo(Status.INVALID);
        assertThat(client.sendMessage("software-developer", "go", null, java.util.Map.of("Bad Header", "x")).status())
                .isEqualTo(Status.INVALID);
    }

    @Test
    void readsTaskArtifactsAndReportsJsonRpcErrors() {
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","result":{"kind":"task","id":"t","status":{"state":"completed"},
                 "artifacts":[{"artifactId":"a","parts":[{"kind":"text","text":"from task"}]}]}}"""));
        assertThat(client.sendMessage("qa-engineer", "hi", null).text()).isEqualTo("from task");

        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","error":{"code":-32600,"message":"Request not permitted","data":{"reason":"TENANT_FORBIDDEN"}}}"""));
        var denied = client.sendMessage("qa-engineer", "hi", null);
        assertThat(denied.status()).isEqualTo(Status.INVALID);
        assertThat(denied.error()).contains("-32600", "TENANT_FORBIDDEN");
    }

    @Test
    void unconfiguredProviderNeverCallsOut() {
        var unconfigured = new LiteLlmA2AProviderClient(config(null, null));
        assertThat(unconfigured.configured()).isFalse();
        assertThat(unconfigured.listAgents().status()).isEqualTo(Status.NOT_CONFIGURED);
        assertThat(unconfigured.agentCard("qa-engineer").status()).isEqualTo(Status.NOT_CONFIGURED);
        assertThat(unconfigured.sendMessage("qa-engineer", "hi", null).status()).isEqualTo(Status.NOT_CONFIGURED);
        assertThat(unconfigured.http()).isEmpty();
    }

    @Test
    void aMissingOrMalformedCardIsClassified() {
        server.enqueue(new MockResponse().setResponseCode(404));
        assertThat(client.agentCard("qa-engineer").status()).isEqualTo(Status.NOT_FOUND);
        server.enqueue(new MockResponse().setBody("[]"));
        assertThat(client.agentCard("qa-engineer").status()).isEqualTo(Status.INVALID);
    }

    @Test
    void messagesAreValidatedRejectedCallsClassifiedAndTextPartsJoined() {
        assertThat(client.sendMessage("qa-engineer", " ", null).status()).isEqualTo(Status.INVALID);

        server.enqueue(new MockResponse().setResponseCode(401));
        assertThat(client.sendMessage("qa-engineer", "hi", null).status()).isEqualTo(Status.UNAUTHORIZED);
        server.enqueue(new MockResponse().setResponseCode(400));
        assertThat(client.sendMessage("qa-engineer", "hi", null).status()).isEqualTo(Status.INVALID);

        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","result":{"kind":"message","parts":[{"kind":"text","text":"one"},{"kind":"text","text":"two"}]}}"""));
        assertThat(client.sendMessage("qa-engineer", "hi", null).text()).isEqualTo("one\ntwo");
    }

    @Test
    void aProviderWithoutHeaderForwardingRefusesForwardedHeaders() {
        var calls = new java.util.ArrayList<String>();
        A2AProviderClient basic = new A2AProviderClient() {
            public String id() {
                return "basic";
            }

            public String name() {
                return "Basic";
            }

            public boolean configured() {
                return true;
            }

            public Listing listAgents() {
                return null;
            }

            public CardResult agentCard(String agentName) {
                return null;
            }

            public MessageResult sendMessage(String agentName, String text, String callerAuthorization) {
                calls.add(agentName);
                return new MessageResult(Status.OK, "ok", null);
            }
        };

        assertThat(basic.callerAuthorization()).isEmpty();
        assertThat(basic.sendMessage("qa", "hi", null, java.util.Map.of("x-run", "1")).status()).isEqualTo(Status.INVALID);
        assertThat(basic.sendMessage("qa", "hi", null, java.util.Map.of()).text()).isEqualTo("ok");
        assertThat(calls).containsExactly("qa");
    }

    @Test
    void providerSettingsBind() {
        var p = config("http://litellm:4000", "sk");
        p.setId("acme");
        p.setConnectTimeout(java.time.Duration.ofSeconds(1));
        p.setReadTimeout(java.time.Duration.ofSeconds(2));
        p.setMessageTimeout(java.time.Duration.ofSeconds(3));

        assertThat(p.getId()).isEqualTo("acme");
        assertThat(p.getPublicUrl()).isEqualTo("http://localhost:4100/");
        assertThat(p.getConnectTimeout()).hasSeconds(1);
        assertThat(p.getReadTimeout()).hasSeconds(2);
        assertThat(p.getMessageTimeout()).hasSeconds(3);
    }

    // ---- tasks: non-blocking send, tasks/get, tasks/cancel ----

    static final String WORKING_TASK = """
            {"jsonrpc":"2.0","id":"1","result":{"kind":"task","id":"t-1","contextId":"c",
             "status":{"state":"submitted","timestamp":"2026-12-10T10:00:00Z"},"metadata":{"agentId":"qa-engineer"}}}""";

    @Test
    void aNonBlockingSendAsksForATaskAndReturnsIt() throws Exception {
        server.enqueue(new MockResponse().setBody(WORKING_TASK));

        var result = client.submitMessage("qa-engineer", "test it", "Bearer jwt", java.util.Map.of("x-openjcockpit-workflow-run", "run-7"));

        assertThat(result.status()).isEqualTo(Status.OK);
        assertThat(result.text()).isNull();
        assertThat(result.task()).isEqualTo(new A2AProviderClient.TaskView("t-1", "submitted", null, "", "", null));
        var request = server.takeRequest(1, TimeUnit.SECONDS);
        assertThat(request.getBody().readUtf8()).contains("\"method\":\"message/send\"",
                "\"configuration\":{\"blocking\":false}");
        assertThat(request.getHeader("x-a2a-qa-engineer-authorization")).isEqualTo("Bearer jwt");
        assertThat(request.getHeader("x-a2a-qa-engineer-x-openjcockpit-workflow-run")).isEqualTo("run-7");
    }

    @Test
    void aNonBlockingSendToAnAgentWithoutTasksGetsItsDirectAnswer() throws Exception {
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","result":{"kind":"message","role":"agent","parts":[{"kind":"text","text":"now"}]}}"""));
        assertThat(client.submitMessage("qa-engineer", "hi", null, java.util.Map.of()))
                .isEqualTo(new A2AProviderClient.SubmitResult(Status.OK, "now", null, null));

        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","result":{"kind":"message","role":"agent","parts":[]}}"""));
        assertThat(client.submitMessage("qa-engineer", "hi", null, java.util.Map.of()).status()).isEqualTo(Status.INVALID);
        assertThat(client.submitMessage("qa-engineer", " ", null, java.util.Map.of()).status()).isEqualTo(Status.INVALID);
        assertThat(client.submitMessage("qa-engineer", "hi", null, java.util.Map.of("authorization", "x")).status())
                .isEqualTo(Status.INVALID);
        server.enqueue(new MockResponse().setResponseCode(503));
        assertThat(client.submitMessage("qa-engineer", "hi", null, null).status()).isEqualTo(Status.UNAVAILABLE);
    }

    @Test
    void aBlockingSendThatGetsAnUnfinishedTaskReportsItsState() {
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","result":{"kind":"task","id":"t","status":{"state":"failed",
                 "message":{"kind":"message","role":"agent","parts":[{"kind":"text","text":"Internal error"}]}}}}"""));
        var failed = client.sendMessage("qa-engineer", "hi", null);
        assertThat(failed.status()).isEqualTo(Status.INVALID);
        assertThat(failed.error()).isEqualTo("task failed: Internal error");

        server.enqueue(new MockResponse().setBody(WORKING_TASK));
        assertThat(client.sendMessage("qa-engineer", "hi", null).error()).isEqualTo("task submitted");
    }

    @Test
    void tasksArePolledAndCancelledWithTheCallerIdentity() throws Exception {
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","result":{"kind":"task","id":"t-1","status":{"state":"completed"},
                 "artifacts":[{"artifactId":"a","parts":[{"kind":"text","text":"done"}]}],
                 "metadata":{"agentVersion":"1.2.0"}}}"""));
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","result":{"kind":"task","id":"t-2","status":{"state":"working",
                 "message":{"kind":"message","role":"agent","parts":[{"kind":"text","text":"Cancel requested; the agent stops after its current model call"}]}},
                 "metadata":{"stopping":"CANCEL_REQUESTED","stopRequestedAt":"2026-12-10T10:00:00Z"}}}"""));

        var polled = client.getTask("qa-engineer", "t-1", "Bearer jwt");
        var cancelled = client.cancelTask("qa-engineer", "t-2", "Bearer jwt");

        assertThat(polled.task()).isEqualTo(new A2AProviderClient.TaskView("t-1", "completed", null, "", "done", null));
        assertThat(cancelled.task().stopping()).isTrue();
        assertThat(cancelled.task().stoppingReason()).isEqualTo("CANCEL_REQUESTED");
        assertThat(cancelled.task().statusText()).startsWith("Cancel requested");
        var get = server.takeRequest(1, TimeUnit.SECONDS);
        assertThat(get.getPath()).isEqualTo("/a2a/qa-engineer");
        assertThat(get.getHeader("x-a2a-qa-engineer-authorization")).isEqualTo("Bearer jwt");
        assertThat(get.getBody().readUtf8()).contains("\"method\":\"tasks/get\"", "\"params\":{\"id\":\"t-1\"}");
        assertThat(server.takeRequest(1, TimeUnit.SECONDS).getBody().readUtf8()).contains("\"method\":\"tasks/cancel\"");
    }

    @Test
    void taskErrorsAreClassified() {
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","error":{"code":-32001,"message":"Task not found"}}"""));
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","error":{"code":-32002,"message":"Task cannot be canceled: it is completed"}}"""));
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","error":{"code":-32603,"message":"Task store temporarily unavailable","data":{"reason":"TASK_STORE_UNAVAILABLE"}}}"""));
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","error":{"code":-32603,"message":"Internal error"}}"""));
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","result":{"kind":"message","parts":[]}}"""));
        server.enqueue(new MockResponse().setResponseCode(502));

        assertThat(client.getTask("qa-engineer", "t", null).status()).isEqualTo(Status.NOT_FOUND);
        var notCancelable = client.cancelTask("qa-engineer", "t", null);
        assertThat(notCancelable.status()).isEqualTo(Status.INVALID);
        assertThat(notCancelable.error()).contains("-32002");
        assertThat(client.getTask("qa-engineer", "t", null).status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(client.getTask("qa-engineer", "t", null).status()).isEqualTo(Status.INVALID);
        assertThat(client.getTask("qa-engineer", "t", null).error()).isEqualTo("reply is not a task");
        assertThat(client.getTask("qa-engineer", "t", null).status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(client.getTask("qa-engineer", "bad id!", null).status()).isEqualTo(Status.INVALID);
        assertThat(client.getTask("Not A Slug", "t", null).status()).isEqualTo(Status.INVALID);
        assertThat(client.getTask("qa-engineer", null, null).status()).isEqualTo(Status.INVALID);
        var unconfigured = new LiteLlmA2AProviderClient(config(null, null));
        assertThat(unconfigured.getTask("qa-engineer", "t", null).status()).isEqualTo(Status.NOT_CONFIGURED);
        assertThat(unconfigured.submitMessage("qa-engineer", "hi", null, null).status()).isEqualTo(Status.NOT_CONFIGURED);
    }

    @Test
    void a2a10TasksAndStatesAreNormalised() {
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","result":{"task":{"id":"t-1","status":{"state":"TASK_STATE_INPUT_REQUIRED"}}}}"""));
        var task = client.getTask("qa-engineer", "t-1", null).task();
        assertThat(task.state()).isEqualTo("input-required");
        assertThat(task.needsInput()).isTrue();
        assertThat(LiteLlmA2AProviderClient.state("TASK_STATE_CANCELLED")).isEqualTo("canceled");
        assertThat(LiteLlmA2AProviderClient.state("completed")).isEqualTo("completed");
    }
}
