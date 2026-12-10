package nl.metafactory.agents.a2a.client;

import nl.metafactory.agents.a2a.client.AgentCardMetadata;
import nl.metafactory.agents.a2a.client.LiteLlmAgentMetadataClient;
import nl.metafactory.common.agentdefinition.LiteLlmHttpClient;
import nl.metafactory.common.agentdefinition.Identifiers;
import nl.metafactory.common.agentdefinition.SourceStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * {@link A2AProviderClient} for the LiteLLM A2A Gateway. Routes verified in the pinned LiteLLM
 * v1.101.2 source: {@code GET /v1/agents} (registry), {@code GET /a2a/{name}/.well-known/agent-card.json}
 * (hosted card, url rewritten to the proxy), {@code POST /a2a/{name}} (JSON-RPC {@code message/send};
 * header {@code x-a2a-<name>-authorization} is forwarded to the agent as {@code authorization}).
 * LiteLLM shows a non-admin key only explicitly granted agents, so the configured key needs
 * {@code object_permission.agents} grants and the matching {@code allowed_routes}.
 */
public class LiteLlmA2AProviderClient implements A2AProviderClient {

    public static final String TYPE = "litellm";
    static final String CARD_PATH = "/.well-known/agent-card.json";

    private final A2AProvidersProperties.Provider config;
    private final LiteLlmHttpClient http;
    private final LiteLlmHttpClient messageHttp;
    private final LiteLlmAgentMetadataClient registry;
    private final ClientCredentialsTokens callerTokens;

    public LiteLlmA2AProviderClient(A2AProvidersProperties.Provider config) {
        this(config, true);
    }

    /** {@code callerIdentity} false: agents are called without a caller token, even when one is configured. */
    public LiteLlmA2AProviderClient(A2AProvidersProperties.Provider config, boolean callerIdentity) {
        this.config = config;
        boolean usable = config.getBaseUrl() != null && !config.getBaseUrl().isBlank()
                && config.getApiKey() != null && !config.getApiKey().isBlank();
        this.callerTokens = new ClientCredentialsTokens(
                callerIdentity ? config.getCallerAuth() : new A2AProvidersProperties.Provider.CallerAuth(),
                java.time.Clock.systemUTC());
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
    public String id() {
        return config.effectiveId();
    }

    @Override
    public String name() {
        return config.getName() == null || config.getName().isBlank() ? "LiteLLM" : config.getName();
    }

    @Override
    public boolean configured() {
        return http != null;
    }

    @Override
    public Optional<String> callerAuthorization() {
        return callerTokens.authorization();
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

    @Override
    public CardResult agentCard(String agentName) {
        if (!configured()) {
            return new CardResult(Status.NOT_CONFIGURED, null);
        }
        if (!Identifiers.isSlug(agentName)) {
            return new CardResult(Status.NOT_FOUND, null);
        }
        var response = http.get("/a2a/{name}" + CARD_PATH, agentName);
        if (response.status() != SourceStatus.FOUND) {
            return new CardResult(map(response.status()), null);
        }
        if (!(response.body() instanceof ObjectNode card)) {
            return new CardResult(Status.INVALID, null);
        }
        String gateway = gatewayUrl(agentName);
        card.put("url", gateway);
        if (card.get("supportedInterfaces") instanceof ArrayNode interfaces && !interfaces.isEmpty()
                && interfaces.get(0) instanceof ObjectNode first) {
            first.put("url", gateway);
        }
        return new CardResult(Status.OK, card);
    }

    @Override
    public MessageResult sendMessage(String agentName, String text, String callerAuthorization) {
        return sendMessage(agentName, text, callerAuthorization, Map.of());
    }

    private static final java.util.regex.Pattern HEADER_NAME = java.util.regex.Pattern.compile("^[a-z0-9][a-z0-9-]{0,63}$");
    private static final java.util.regex.Pattern TASK_ID = java.util.regex.Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");

    @Override
    public MessageResult sendMessage(String agentName, String text, String callerAuthorization,
                                     Map<String, String> forwardedHeaders) {
        var reply = send(agentName, text, callerAuthorization, forwardedHeaders, false);
        if (reply.status() != Status.OK) {
            return new MessageResult(reply.status(), null, reply.error());
        }
        if (reply.task() != null) {
            // a blocking call answered with a task: only its finished reply counts
            return reply.task().completed() && !reply.task().text().isEmpty()
                    ? new MessageResult(Status.OK, reply.task().text(), null)
                    : new MessageResult(Status.INVALID, null, "task " + reply.task().state()
                    + (reply.task().statusText().isEmpty() ? "" : ": " + reply.task().statusText()));
        }
        return new MessageResult(Status.OK, reply.text(), null);
    }

    @Override
    public SubmitResult submitMessage(String agentName, String text, String callerAuthorization,
                                      Map<String, String> forwardedHeaders) {
        return send(agentName, text, callerAuthorization, forwardedHeaders, true);
    }

    private SubmitResult send(String agentName, String text, String callerAuthorization,
                              Map<String, String> forwardedHeaders, boolean nonBlocking) {
        if (!configured()) {
            return new SubmitResult(Status.NOT_CONFIGURED, null, null, "provider not configured");
        }
        if (!Identifiers.isSlug(agentName) || text == null || text.isBlank()) {
            return new SubmitResult(Status.INVALID, null, null, "invalid agent name or empty message");
        }
        var params = new java.util.LinkedHashMap<String, Object>();
        params.put("message", Map.of("kind", "message", "role", "user",
                "messageId", UUID.randomUUID().toString(),
                "parts", java.util.List.of(Map.of("kind", "text", "text", text))));
        if (nonBlocking) {
            params.put("configuration", Map.of("blocking", false));
        }
        var headers = callerHeaders(agentName, callerAuthorization);
        if (forwardedHeaders != null) {
            for (var header : forwardedHeaders.entrySet()) {
                if (!HEADER_NAME.matcher(header.getKey()).matches() || "authorization".equals(header.getKey())) {
                    return new SubmitResult(Status.INVALID, null, null, "invalid forwarded header");
                }
                // LiteLLM v1.101.2 forwards x-a2a-<agent_name>-<header> to the agent as <header>
                headers.put("x-a2a-" + agentName + "-" + header.getKey(), header.getValue());
            }
        }
        // the send may run the whole agent (a provider without task support): the long message timeout applies
        var rpc = rpc(messageHttp, agentName, "message/send", params, headers);
        if (rpc.status() != Status.OK) {
            return new SubmitResult(rpc.status(), null, null, rpc.error());
        }
        JsonNode result = rpc.result();
        if (isTask(result)) {
            return new SubmitResult(Status.OK, null, toTask(result), null);
        }
        // A2A 0.3: Message (kind=message); 1.0: {"message": {...}}
        JsonNode message = result.has("message") ? result.get("message") : result;
        var out = new StringBuilder();
        appendText(message.path("parts"), out);
        return out.isEmpty() ? new SubmitResult(Status.INVALID, null, null, "reply contains no text")
                : new SubmitResult(Status.OK, out.toString(), null, null);
    }

    @Override
    public TaskResult getTask(String agentName, String taskId, String callerAuthorization) {
        return taskCall(agentName, taskId, callerAuthorization, "tasks/get");
    }

    @Override
    public TaskResult cancelTask(String agentName, String taskId, String callerAuthorization) {
        return taskCall(agentName, taskId, callerAuthorization, "tasks/cancel");
    }

    private TaskResult taskCall(String agentName, String taskId, String callerAuthorization, String method) {
        if (!configured()) {
            return new TaskResult(Status.NOT_CONFIGURED, null, "provider not configured");
        }
        if (!Identifiers.isSlug(agentName) || taskId == null || !TASK_ID.matcher(taskId).matches()) {
            return new TaskResult(Status.INVALID, null, "invalid agent name or task id");
        }
        var rpc = rpc(http, agentName, method, Map.of("id", taskId), callerHeaders(agentName, callerAuthorization));
        if (rpc.status() != Status.OK) {
            return new TaskResult(rpc.status(), null, rpc.error());
        }
        return isTask(rpc.result()) ? new TaskResult(Status.OK, toTask(rpc.result()), null)
                : new TaskResult(Status.INVALID, null, "reply is not a task");
    }

    private static java.util.LinkedHashMap<String, String> callerHeaders(String agentName, String callerAuthorization) {
        var headers = new java.util.LinkedHashMap<String, String>();
        if (callerAuthorization != null && !callerAuthorization.isBlank()) {
            headers.put("x-a2a-" + agentName + "-authorization", callerAuthorization);
        }
        return headers;
    }

    private record Rpc(Status status, JsonNode result, String error) {
    }

    /** One JSON-RPC call through the gateway; JSON-RPC errors are classified (task not found, not cancelable). */
    private Rpc rpc(LiteLlmHttpClient client, String agentName, String method, Map<String, ?> params,
                    Map<String, String> headers) {
        var body = Map.of("jsonrpc", "2.0", "id", UUID.randomUUID().toString(), "method", method, "params", params);
        var response = client.post("/a2a/" + agentName, body, headers);
        if (response.status() != SourceStatus.FOUND) {
            return new Rpc(map(response.status()), null, response.reason());
        }
        JsonNode rpc = response.body();
        if (rpc.get("error") instanceof JsonNode error && error.isObject()) {
            int code = error.path("code").asInt();
            String reason = error.path("data").path("reason").asString("");
            String summary = code + " " + error.path("message").asString("") + (reason.isEmpty() ? "" : " (" + reason + ")");
            Status status = switch (code) {
                case TASK_NOT_FOUND -> Status.NOT_FOUND;
                // transient at the agent: its task store or definitions are briefly unavailable, it is shutting down
                case INTERNAL_ERROR -> TRANSIENT_REASONS.contains(reason) ? Status.UNAVAILABLE : Status.INVALID;
                default -> Status.INVALID;
            };
            return new Rpc(status, null, summary);
        }
        return new Rpc(Status.OK, rpc.path("result"), null);
    }

    static final int TASK_NOT_FOUND = -32001;
    static final int INTERNAL_ERROR = -32603;
    private static final java.util.Set<String> TRANSIENT_REASONS =
            java.util.Set.of("TASK_STORE_UNAVAILABLE", "UNAVAILABLE");

    /** A2A 0.3 {@code kind=task}; 1.0 {@code {"task": {...}}} is unwrapped by {@link #toTask}. */
    private static boolean isTask(JsonNode result) {
        return "task".equals(result.path("kind").asString("")) || result.get("task") instanceof JsonNode t && t.isObject();
    }

    static TaskView toTask(JsonNode result) {
        JsonNode task = result.get("task") instanceof JsonNode t && t.isObject() ? t : result;
        var statusText = new StringBuilder();
        appendText(task.path("status").path("message").path("parts"), statusText);
        var text = new StringBuilder();
        for (JsonNode artifact : task.path("artifacts")) {
            appendText(artifact.path("parts"), text);
        }
        JsonNode meta = task.path("metadata");
        String stopping = meta.path("stopping").asString("");
        String reason = meta.path("reason").asString("");
        return new TaskView(task.path("id").asString(""), state(task.path("status").path("state").asString("")),
                stopping.isEmpty() ? null : stopping, statusText.toString(), text.toString(),
                reason.isEmpty() ? null : reason);
    }

    /** {@code completed} (0.3) and {@code TASK_STATE_COMPLETED} (1.0) alike become {@code completed}. */
    static String state(String wire) {
        String s = wire.toLowerCase(java.util.Locale.ROOT);
        if (s.startsWith("task_state_")) {
            s = s.substring("task_state_".length());
        }
        s = s.replace('_', '-');
        return "cancelled".equals(s) ? "canceled" : s;
    }

    private static void appendText(JsonNode parts, StringBuilder out) {
        for (JsonNode part : parts) {
            if (part.get("text") instanceof JsonNode t && t.isString()) {
                if (!out.isEmpty()) {
                    out.append('\n');
                }
                out.append(t.asString());
            }
        }
    }

    String gatewayUrl(String agentName) {
        return config.effectivePublicUrl() + "/a2a/" + agentName;
    }

    private Agent toAgent(AgentCardMetadata m) {
        String gateway = gatewayUrl(m.agentName());
        return new Agent(m.litellmAgentId(), m.agentName(), m.description(), gateway, gateway + CARD_PATH, m.url(),
                m.protocolVersion(), m.cardVersion(), m.streaming(),
                m.skills().stream().map(s -> s.name() != null ? s.name() : s.id()).toList());
    }

    private static Status map(SourceStatus status) {
        return switch (status) {
            case NOT_FOUND -> Status.NOT_FOUND;
            case UNAUTHORIZED -> Status.UNAUTHORIZED;
            case INVALID -> Status.INVALID;
            default -> Status.UNAVAILABLE;
        };
    }
}
