package nl.metafactory.aicontrol.config;

import nl.metafactory.common.mcp.GitMcpGateway;
import nl.metafactory.common.mcp.LiteLlmMcpToolClient;
import nl.metafactory.common.oauth.ClientCredentialsTokens;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Optional;
import java.util.function.Supplier;

/** The git MCP gateway (via LiteLLM) and ai-control's service identity for git-workspace jobs. */
@Configuration
public class GitWorkspaceConfig {

    private static final Logger log = LoggerFactory.getLogger(GitWorkspaceConfig.class);

    @Bean
    GitMcpGateway gitMcpGateway(GitWorkspaceProperties properties,
                                @Qualifier("jobServiceTokens") ClientCredentialsTokens serviceTokens) {
        var gateway = properties.getGateway();
        if (gateway.isKeycloakAuthEnabled()) {
            log.info("LiteLLM MCP gateway: Keycloak service authentication enabled (service identity {})",
                    serviceTokens.configured() ? "configured" : "NOT configured: every MCP call will be refused");
        }
        return new GitMcpGateway(new LiteLlmMcpToolClient(new LiteLlmMcpToolClient.Config(
                gateway.getBaseUrl(), gateway.getApiKey(), gateway.getServerId(), gateway.getTimeout(),
                gatewayAuthorization(gateway, serviceTokens))));
    }

    /**
     * {@code Authorization} of every MCP call: none when Keycloak authentication of the gateway is off (LiteLLM
     * reached directly, virtual key only); otherwise ai-control's service token, fetched per call so the cached
     * token is refreshed before it expires. Enabled without a service identity fails closed: the call is refused
     * instead of being sent without a token.
     */
    static Supplier<Optional<String>> gatewayAuthorization(GitWorkspaceProperties.Gateway gateway,
                                                           ClientCredentialsTokens serviceTokens) {
        if (!gateway.isKeycloakAuthEnabled()) {
            return Optional::empty;
        }
        return () -> Optional.of(serviceTokens.authorization().orElseThrow(() -> new IllegalStateException(
                "LiteLLM MCP gateway requires a Keycloak service identity")));
    }

    /** Named so the job path can never confuse it with the user's relayed bearer token. */
    @Bean
    ClientCredentialsTokens jobServiceTokens(GitWorkspaceProperties properties) {
        var identity = properties.getServiceIdentity();
        return new ClientCredentialsTokens(new ClientCredentialsTokens.Config(
                identity.getTokenUrl(), identity.getClientId(), identity.getClientSecret()));
    }
}
