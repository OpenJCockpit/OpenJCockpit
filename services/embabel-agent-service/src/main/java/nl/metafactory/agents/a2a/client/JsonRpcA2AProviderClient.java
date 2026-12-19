package nl.metafactory.agents.a2a.client;

import nl.metafactory.common.agentdefinition.Identifiers;
import nl.metafactory.common.agentdefinition.LiteLlmHttpClient;
import nl.metafactory.common.agentdefinition.SourceStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * What every A2A provider has in common: agent cards at {@code GET /a2a/{name}/.well-known/agent-card.json} and
 * JSON-RPC ({@code message/send}, {@code tasks/get}, {@code tasks/cancel}) at {@code POST /a2a/{name}}. Subclasses
 * know how to list agents and which headers reach the agent.
 */
abstract class JsonRpcA2AProviderClient implements A2AProviderClient {

    static final String CARD_PATH = "/.well-known/agent-card.json";

    protected final A2AProvidersProperties.Provider config;
    protected final ClientCredentialsTokens callerTokens;

    /** {@code callerIdentity} false: agents are called without a caller token, even when one is configured. */
    JsonRpcA2AProviderClient(A2AProvidersProperties.Provider config, boolean callerIdentity) {
        this.config = config;
        this.callerTokens = new ClientCredentialsTokens(
                callerIdentity ? config.getCallerAuth() : new A2AProvidersProperties.Provider.CallerAuth(),
                java.time.Clock.systemUTC());
    }

    /** The connection for short calls; only used when {@link #configured()}. */
    abstract LiteLlmHttpClient connection();

    /** The connection for {@code message/send}, which may take as long as the agent's run. */
    abstract LiteLlmHttpClient messageConnection();

    /** The request headers that give the agent this authorization and these (valid, lower-case) headers. */
    abstract Map<String, String> agentHeaders(String agentName, String callerAuthorization, Map<String, String> forwarded);

    @Override
    public String id() {
        return config.effectiveId();
    }

    @Override
    public boolean configured() {
        return connection() != null;
    }

    @Override
    public Optional<String> callerAuthorization() {
        return callerTokens.authorization();
    }

    @Override
    public CardResult agentCard(String agentName) {
        if (!configured()) {
            return new CardResult(Status.NOT_CONFIGURED, null);
        }
        if (!Identifiers.isSlug(agentName)) {
            return new CardResult(Status.NOT_FOUND, null);
        }
        var response = connection().get("/a2a/{name}" + CARD_PATH, agentName);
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
        if (forwardedHeaders != null && forwardedHeaders.keySet().stream()
                .anyMatch(name -> !HEADER_NAME.matcher(name).matches() || "authorization".equals(name))) {
            return new SubmitResult(Status.INVALID, null, null, "invalid forwarded header");
        }
        var headers = agentHeaders(agentName, callerAuthorization, forwardedHeaders == null ? Map.of() : forwardedHeaders);
        // the send may run the whole agent (a provider without task support): the long message timeout applies
        var rpc = rpc(messageConnection(), agentName, "message/send", params, headers);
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
        var rpc = rpc(connection(), agentName, method, Map.of("id", taskId), agentHeaders(agentName, callerAuthorization, Map.of()));
        if (rpc.status() != Status.OK) {
            return new TaskResult(rpc.status(), null, rpc.error());
        }
        return isTask(rpc.result()) ? new TaskResult(Status.OK, toTask(rpc.result()), null)
                : new TaskResult(Status.INVALID, null, "reply is not a task");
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

    Agent toAgent(AgentCardMetadata m) {
        String gateway = gatewayUrl(m.agentName());
        return new Agent(m.litellmAgentId(), m.agentName(), m.description(), gateway, gateway + CARD_PATH, m.url(),
                m.protocolVersion(), m.cardVersion(), m.streaming(),
                m.skills().stream().map(s -> s.name() != null ? s.name() : s.id()).toList());
    }

    static Status map(SourceStatus status) {
        return switch (status) {
            case NOT_FOUND -> Status.NOT_FOUND;
            case UNAUTHORIZED -> Status.UNAUTHORIZED;
            case INVALID -> Status.INVALID;
            default -> Status.UNAVAILABLE;
        };
    }
}
