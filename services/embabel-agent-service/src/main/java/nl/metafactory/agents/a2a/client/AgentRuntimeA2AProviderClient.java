package nl.metafactory.agents.a2a.client;

import nl.metafactory.common.agentdefinition.LiteLlmHttpClient;
import nl.metafactory.common.agentdefinition.SourceStatus;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link A2AProviderClient} for an OpenJCockpit agent runtime, called directly instead of through a gateway.
 * {@code GET /a2a} lists the cards of the agents published there for the caller's tenant; an agent that is
 * deactivated disappears from it. The caller identity's Keycloak token is the only credential.
 */
public class AgentRuntimeA2AProviderClient extends JsonRpcA2AProviderClient {

    public static final String TYPE = "agent-runtime";

    private final LiteLlmHttpClient http;
    private final LiteLlmHttpClient messageHttp;

    public AgentRuntimeA2AProviderClient(A2AProvidersProperties.Provider config, boolean callerIdentity) {
        super(config, callerIdentity);
        boolean usable = config.getBaseUrl() != null && !config.getBaseUrl().isBlank();
        this.http = usable ? LiteLlmHttpClient.withoutKey(config.getBaseUrl(), config.getConnectTimeout(),
                config.getReadTimeout(), callerTokens::authorization) : null;
        this.messageHttp = usable ? LiteLlmHttpClient.withoutKey(config.getBaseUrl(), config.getConnectTimeout(),
                config.getMessageTimeout(), callerTokens::authorization) : null;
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
        return config.getName() == null || config.getName().isBlank() ? "Agent runtime" : config.getName();
    }

    @Override
    public Listing listAgents() {
        if (!configured()) {
            return new Listing(Status.NOT_CONFIGURED, List.of(), 0, "Set base-url for A2A provider " + name());
        }
        var response = http.get("/a2a");
        if (response.status() != SourceStatus.FOUND) {
            return new Listing(map(response.status()), List.of(), 0, response.reason());
        }
        if (!response.body().isArray()) {
            return new Listing(Status.INVALID, List.of(), 0, "agent list is not an array");
        }
        var agents = new ArrayList<Agent>();
        for (JsonNode card : response.body()) {
            String name = card.path("name").asString("");
            var parsed = LiteLlmAgentMetadataClient.parseCard(name, name, card);
            if (!name.isBlank() && parsed.status() == SourceStatus.FOUND) {
                agents.add(toAgent(parsed.metadata()));
            }
        }
        return new Listing(Status.OK, agents, response.body().size() - agents.size(), null);
    }

    /** The runtime is the agent's own server, so headers arrive as they are sent. */
    @Override
    Map<String, String> agentHeaders(String agentName, String callerAuthorization, Map<String, String> forwarded) {
        var headers = new LinkedHashMap<>(forwarded);
        if (callerAuthorization != null && !callerAuthorization.isBlank()) {
            headers.put("authorization", callerAuthorization);
        }
        return headers;
    }
}
