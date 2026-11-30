package nl.metafactory.aicontrol.config;

import com.sun.net.httpserver.HttpServer;
import nl.metafactory.common.mcp.GitMcpGateway;
import nl.metafactory.common.mcp.LiteLlmMcpToolClient;
import nl.metafactory.common.oauth.ClientCredentialsTokens;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The {@link GitMcpGateway} bean against a local stand-in for the gateway (and for Keycloak's token endpoint):
 * the headers and body every git MCP call really sends, with Keycloak authentication of the gateway off and on.
 */
class GitWorkspaceConfigTest {

    private static final String REPO = "https://github.com/acme/demo.git";
    private static final String OK = "{\"content\":[{\"type\":\"text\",\"text\":"
            + "\"{\\\"success\\\":true,\\\"message\\\":\\\"ok\\\",\\\"branch\\\":\\\"b\\\",\\\"commitHash\\\":null}\"}],"
            + "\"isError\":false}";

    record Captured(String path, String authorization, String apiKey, String body) {
    }

    private HttpServer server;
    private final List<Captured> mcpCalls = new CopyOnWriteArrayList<>();
    private final AtomicInteger tokenRequests = new AtomicInteger();
    private String baseUrl;

    @BeforeEach
    void startGateway() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp-rest/tools/call", exchange -> {
            mcpCalls.add(new Captured(exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("x-litellm-api-key"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            respond(exchange, OK);
        });
        server.createContext("/token", exchange -> {
            int n = tokenRequests.incrementAndGet();
            respond(exchange, "{\"access_token\":\"kc-" + n + "\",\"expires_in\":300}");
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @AfterEach
    void stopGateway() {
        server.stop(0);
    }

    private GitWorkspaceProperties properties(boolean keycloakAuth) {
        var properties = new GitWorkspaceProperties();
        properties.getGateway().setBaseUrl(baseUrl);
        properties.getGateway().setApiKey("test-litellm-key");
        properties.getGateway().setServerId("openjcockpit_git");
        properties.getGateway().setTimeout(Duration.ofSeconds(5));
        properties.getGateway().setKeycloakAuthEnabled(keycloakAuth);
        return properties;
    }

    /** A token provider that counts its calls and hands out a fixed (or no) authorization. */
    private static final class CountingTokens extends ClientCredentialsTokens {
        final AtomicInteger calls = new AtomicInteger();
        private final Optional<String> authorization;

        CountingTokens(Optional<String> authorization) {
            super(new ClientCredentialsTokens.Config(null, null, null));
            this.authorization = authorization;
        }

        @Override
        public synchronized Optional<String> authorization() {
            calls.incrementAndGet();
            return authorization;
        }
    }

    private GitMcpGateway gateway(GitWorkspaceProperties properties, ClientCredentialsTokens tokens) {
        return new GitWorkspaceConfig().gitMcpGateway(properties, tokens);
    }

    @Test
    void disabledSendsOnlyTheVirtualKeyAndNeverAsksForAToken() {
        var tokens = new CountingTokens(Optional.of("Bearer test-keycloak-token"));

        var result = gateway(properties(false), tokens).createBranch(REPO, "main", "b", "ws-1");

        assertThat(result.success()).isTrue();
        assertThat(mcpCalls).singleElement().satisfies(call -> {
            assertThat(call.apiKey()).isEqualTo("Bearer test-litellm-key");
            assertThat(call.authorization()).isNull();
        });
        assertThat(tokens.calls).hasValue(0);
    }

    @Test
    void enabledSendsTheKeycloakTokenAndTheVirtualKeyWithAnUnchangedRequest() {
        var tokens = new CountingTokens(Optional.of("Bearer test-keycloak-token"));

        gateway(properties(true), tokens).createBranch(REPO, "main", "b", "ws-1");
        gateway(properties(false), tokens).createBranch(REPO, "main", "b", "ws-1");

        assertThat(mcpCalls).hasSize(2);
        var withAuth = mcpCalls.get(0);
        var without = mcpCalls.get(1);
        assertThat(withAuth.authorization()).isEqualTo("Bearer test-keycloak-token");
        assertThat(withAuth.apiKey()).isEqualTo("Bearer test-litellm-key");
        assertThat(withAuth.path()).isEqualTo("/mcp-rest/tools/call");
        assertThat(withAuth.body()).isEqualTo(without.body())
                .contains("\"server_id\":\"openjcockpit_git\"", "\"name\":\"git_create_branch\"");
    }

    @Test
    void everyGitToolOfTheGatewayCarriesTheToken() {
        var tokens = new CountingTokens(Optional.of("Bearer test-keycloak-token"));
        var gateway = gateway(properties(true), tokens);

        gateway.createBranch(REPO, "main", "b", "ws-1");
        gateway.readFile(REPO, "a.txt", "ws-1");
        gateway.listFiles(REPO, "", "ws-1");
        gateway.writeFile(REPO, "a.txt", "x", "ws-1");
        gateway.commit(REPO, "msg", "n", "n@example.org", "ws-1");
        gateway.push(REPO, "b", "ws-1");

        assertThat(mcpCalls).hasSize(6).allSatisfy(call -> {
            assertThat(call.authorization()).isEqualTo("Bearer test-keycloak-token");
            assertThat(call.apiKey()).isEqualTo("Bearer test-litellm-key");
        });
    }

    @Test
    void enabledWithoutAServiceIdentityFailsClosedWithoutCallingTheGateway() {
        var tokens = new CountingTokens(Optional.empty());

        assertThatThrownBy(() -> gateway(properties(true), tokens).createBranch(REPO, "main", "b", "ws-1"))
                .isInstanceOf(LiteLlmMcpToolClient.McpCallException.class)
                .hasMessageContaining("git_create_branch")
                .hasMessageContaining("no Keycloak token")
                .hasMessageNotContaining("test-litellm-key");
        assertThat(mcpCalls).isEmpty();
    }

    @Test
    void aFailingTokenEndpointFailsClosedWithoutLeakingTheSecret() {
        var tokens = new ClientCredentialsTokens(new ClientCredentialsTokens.Config(
                baseUrl + "/missing-token-endpoint", "openjcockpit-ai-control", "s3cret"));

        assertThatThrownBy(() -> gateway(properties(true), tokens).createBranch(REPO, "main", "b", "ws-1"))
                .isInstanceOf(LiteLlmMcpToolClient.McpCallException.class)
                .hasMessageContaining("no Keycloak token")
                .hasMessageNotContaining("s3cret")
                .hasMessageNotContaining("test-litellm-key");
        assertThat(mcpCalls).isEmpty();
    }

    @Test
    void theAuthorizationIsAskedForOnEveryCallNotOnceAtStartup() {
        var tokens = new CountingTokens(Optional.of("Bearer test-keycloak-token"));
        var gateway = gateway(properties(true), tokens);
        assertThat(tokens.calls).hasValue(0);

        gateway.push(REPO, "b", "ws-1");
        gateway.push(REPO, "b", "ws-1");

        assertThat(tokens.calls).hasValue(2);
    }

    @Test
    void theExistingTokenProviderKeepsCachingItsToken() {
        var properties = properties(true);
        properties.getServiceIdentity().setTokenUrl(baseUrl + "/token");
        properties.getServiceIdentity().setClientId("openjcockpit-ai-control");
        properties.getServiceIdentity().setClientSecret("s3cret");
        var config = new GitWorkspaceConfig();
        var gateway = config.gitMcpGateway(properties, config.jobServiceTokens(properties));

        gateway.push(REPO, "b", "ws-1");
        gateway.push(REPO, "b", "ws-1");

        assertThat(tokenRequests).hasValue(1);
        assertThat(mcpCalls).extracting(Captured::authorization).containsExactly("Bearer kc-1", "Bearer kc-1");
    }
}
