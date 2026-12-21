package nl.metafactory.agents.a2a.client;

import nl.metafactory.agents.a2a.client.A2AProviderClient.Status;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** An agent runtime called directly: plain A2A cards, the caller's token and unchanged headers. */
class AgentRuntimeA2AProviderClientTest {

    static final String CARD = """
            {"protocolVersion":"0.3.0","name":"helper","description":"Helps","url":"http://runtime:8082/a2a/helper",
             "version":"1.0.0-b2","capabilities":{"streaming":false},"skills":[{"id":"helper","name":"helper"}]}""";

    MockWebServer server;
    MockWebServer keycloak;

    @BeforeEach
    void start() throws Exception {
        server = new MockWebServer();
        server.start();
        keycloak = new MockWebServer();
        keycloak.start();
        keycloak.enqueue(new MockResponse().setBody("{\"access_token\":\"kc-1\",\"expires_in\":300}"));
    }

    @AfterEach
    void stop() throws Exception {
        server.shutdown();
        keycloak.shutdown();
    }

    A2AProvidersProperties.Provider config(String baseUrl) {
        var p = new A2AProvidersProperties.Provider();
        p.setType(AgentRuntimeA2AProviderClient.TYPE);
        p.setId("main");
        p.setBaseUrl(baseUrl);
        p.getCallerAuth().setTokenUrl(keycloak.url("/token").toString());
        p.getCallerAuth().setClientId("openjcockpit-a2a");
        p.getCallerAuth().setClientSecret("s3cret");
        return p;
    }

    AgentRuntimeA2AProviderClient client() {
        return new AgentRuntimeA2AProviderClient(config(server.url("/").toString()), true);
    }

    @Test
    void listsThePublishedAgentsWithTheCallersToken() throws Exception {
        server.enqueue(new MockResponse().setBody("[" + CARD + ",{\"name\":\"broken\"},{\"url\":\"http://x\",\"protocolVersion\":\"0.3.0\"}]"));
        var listing = client().listAgents();

        assertThat(listing.status()).isEqualTo(Status.OK);
        assertThat(listing.skippedInvalid()).isEqualTo(2);
        assertThat(listing.agents()).singleElement().satisfies(agent -> {
            assertThat(agent.name()).isEqualTo("helper");
            assertThat(agent.version()).isEqualTo("1.0.0-b2");
            assertThat(agent.url()).isEqualTo(server.url("/a2a/helper").toString());
            assertThat(agent.skills()).containsExactly("helper");
        });
        var request = server.takeRequest();
        assertThat(request.getPath()).isEqualTo("/a2a");
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer kc-1");
        assertThat(request.getHeader("x-litellm-api-key")).isNull();
    }

    @Test
    void startsATaskWithTheWorkflowHeaderAsItIs() throws Exception {
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","result":{"kind":"task","id":"t-1","status":{"state":"submitted"}}}"""));
        var client = client();
        var reply = client.submitMessage("helper", "hi", client.callerAuthorization().orElseThrow(),
                Map.of("x-workflow-run", "run-1"));

        assertThat(reply.task().id()).isEqualTo("t-1");
        var request = server.takeRequest();
        assertThat(request.getPath()).isEqualTo("/a2a/helper");
        assertThat(request.getHeaders().values("Authorization")).containsExactly("Bearer kc-1");
        assertThat(request.getHeader("x-workflow-run")).isEqualTo("run-1");
        assertThat(request.getHeader("x-a2a-helper-x-workflow-run")).isNull();

        assertThat(client.submitMessage("helper", "hi", null, Map.of("authorization", "x")).status()).isEqualTo(Status.INVALID);
    }

    @Test
    void readsACardAndPollsWithoutACallerIdentity() throws Exception {
        var client = new AgentRuntimeA2AProviderClient(config(server.url("/").toString()), false);
        server.enqueue(new MockResponse().setBody(CARD));
        server.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":"1","result":{"kind":"task","id":"t-1","status":{"state":"completed"}}}"""));
        assertThat(client.agentCard("helper").card().path("name").asString()).isEqualTo("helper");
        assertThat(client.getTask("helper", "t-1", " ").task().completed()).isTrue();
        assertThat(server.takeRequest().getHeader("Authorization")).isNull();
        assertThat(server.takeRequest().getHeader("Authorization")).isNull();
    }

    @Test
    void reportsWhyItHasNoAgents() {
        server.enqueue(new MockResponse().setResponseCode(403));
        server.enqueue(new MockResponse().setBody("{}"));
        var client = client();
        assertThat(client.listAgents().status()).isEqualTo(Status.UNAUTHORIZED);
        assertThat(client.listAgents().status()).isEqualTo(Status.INVALID);

        for (String url : new String[]{null, " "}) {
            var unconfigured = new AgentRuntimeA2AProviderClient(config(url), true);
            assertThat(unconfigured.configured()).isFalse();
            assertThat(unconfigured.listAgents().reason()).isEqualTo("Set base-url for A2A provider Agent runtime");
            assertThat(unconfigured.agentCard("helper").status()).isEqualTo(Status.NOT_CONFIGURED);
        }
    }

    @Test
    void usesItsOwnNameOrAGeneralOne() {
        var config = config("http://runtime:8082");
        config.setName(" ");
        assertThat(new AgentRuntimeA2AProviderClient(config, true).name()).isEqualTo("Agent runtime");
        config.setName("Main runtime");
        assertThat(new AgentRuntimeA2AProviderClient(config, true).name()).isEqualTo("Main runtime");
    }
}
