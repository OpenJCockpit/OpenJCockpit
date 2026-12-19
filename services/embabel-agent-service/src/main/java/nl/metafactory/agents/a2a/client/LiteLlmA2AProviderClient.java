package nl.metafactory.agents.a2a.client;

import nl.metafactory.common.agentdefinition.LiteLlmHttpClient;
import nl.metafactory.common.agentdefinition.SourceStatus;

import java.util.Map;
import java.util.Optional;

/**
 * {@link A2AProviderClient} for the LiteLLM A2A Gateway. Routes verified in the pinned LiteLLM
 * v1.101.2 source: {@code GET /v1/agents} (registry), {@code GET /a2a/{name}/.well-known/agent-card.json}
 * (hosted card, url rewritten to the proxy), {@code POST /a2a/{name}} (JSON-RPC {@code message/send};
 * header {@code x-a2a-<name>-authorization} is forwarded to the agent as {@code authorization}).
 * LiteLLM shows a non-admin key only explicitly granted agents, so the configured key needs
 * {@code object_permission.agents} grants and the matching {@code allowed_routes}.
 */
public class LiteLlmA2AProviderClient extends JsonRpcA2AProviderClient {

    public static final String TYPE = "litellm";

    private final LiteLlmHttpClient http;
    private final LiteLlmHttpClient messageHttp;
    private final LiteLlmAgentMetadataClient registry;

    public LiteLlmA2AProviderClient(A2AProvidersProperties.Provider config) {
        this(config, true);
    }

    /** {@code callerIdentity} false: agents are called without a caller token, even when one is configured. */
    public LiteLlmA2AProviderClient(A2AProvidersProperties.Provider config, boolean callerIdentity) {
        super(config, callerIdentity);
        boolean usable = config.getBaseUrl() != null && !config.getBaseUrl().isBlank()
                && config.getApiKey() != null && !config.getApiKey().isBlank();
        // Every LiteLLM request: the virtual key in x-litellm-api-key, the caller identity's Keycloak token in
        // Authorization (for a proxy in front of LiteLLM). No caller identity: no Authorization header.
        this.http = usable ? new LiteLlmHttpClient(config.getBaseUrl(), config.getApiKey(),
                config.getConnectTimeout(), config.getReadTimeout(), callerTokens::authorization) : null;
        this.messageHttp = usable ? new LiteLlmHttpClient(config.getBaseUrl(), config.getApiKey(),
                config.getConnectTimeout(), config.getMessageTimeout(), callerTokens::authorization) : null;
        this.registry = usable ? new LiteLlmAgentMetadataClient(http) : null;
    }

    /** The provider's HTTP connection, for LiteLLM-specific management calls (e.g. policy checks). */
    public Optional<LiteLlmHttpClient> http() {
        return Optional.ofNullable(http);
    }

    @Override
    LiteLlmHttpClient connection() {
        return http;
    }

    @Override
    LiteLlmHttpClient messageConnection() {
        return messageHttp;
    }

    @Override
    public String name() {
        return config.getName() == null || config.getName().isBlank() ? "LiteLLM" : config.getName();
    }

    @Override
    public Listing listAgents() {
        if (!configured()) {
            return new Listing(Status.NOT_CONFIGURED, java.util.List.of(), 0,
                    "Set base-url and api-key for A2A provider " + name());
        }
        var result = registry.listAll();
        if (result.status() != SourceStatus.FOUND) {
            return new Listing(map(result.status()), java.util.List.of(), 0, result.reason());
        }
        return new Listing(Status.OK, result.agents().stream().map(this::toAgent).toList(), result.skippedInvalid(), null);
    }

    /** LiteLLM forwards {@code x-a2a-<agent_name>-<header>} to the agent as {@code <header>} (v1.101.2). */
    @Override
    Map<String, String> agentHeaders(String agentName, String callerAuthorization, Map<String, String> forwarded) {
        var headers = new java.util.LinkedHashMap<String, String>();
        if (callerAuthorization != null && !callerAuthorization.isBlank()) {
            headers.put("x-a2a-" + agentName + "-authorization", callerAuthorization);
        }
        forwarded.forEach((name, value) -> headers.put("x-a2a-" + agentName + "-" + name, value));
        return headers;
    }
}
