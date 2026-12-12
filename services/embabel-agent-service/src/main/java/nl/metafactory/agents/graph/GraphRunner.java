package nl.metafactory.agents.graph;

import nl.metafactory.agents.approval.ApprovalGateCoordinator;
import nl.metafactory.agents.approval.StageChangeReports;
import nl.metafactory.agents.config.GraphExecutionProperties;
import nl.metafactory.agents.graph.GraphModel.Edge;
import nl.metafactory.agents.graph.GraphModel.Node;
import nl.metafactory.agents.graph.GraphRunState.PendingDecision;
import nl.metafactory.agents.graph.GraphRunState.Token;
import nl.metafactory.agents.orchestration.AgentRunOutputs;
import nl.metafactory.agents.orchestration.AgentRunStore;
import nl.metafactory.agents.orchestration.PipelineState;
import nl.metafactory.agents.orchestration.RunCheckpoints;
import nl.metafactory.agents.orchestration.RunFailureDiagnostics;
import nl.metafactory.agents.orchestration.RunStatuses;
import nl.metafactory.agents.workflow.DefinitionFileReadException;
import nl.metafactory.agents.workflow.agents.AgentInvocationException;
import nl.metafactory.agents.workflow.agents.AgentRef;
import nl.metafactory.agents.workflow.agents.AgentRunObserver;
import nl.metafactory.agents.workflow.agents.AgentWorkflowProperties;
import nl.metafactory.agents.workflow.agents.WorkflowAgentInvoker;
import nl.metafactory.agents.workflowrun.WorkflowRunScopes;
import nl.metafactory.agents.workflowtrigger.WorkflowOrbRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The graph interpreter (graph-execution spec section 5): a saved graph runs as drawn. A frontier of tokens
 * is consumed one at a time in a deterministic order (the stored edge order, FIFO); conditions pick one port,
 * joins wait for their live inputs, loops re-enter a node under a new execution key ({@code node#n}) bounded by
 * {@code settings.maxIterations}, and an approval node parks the whole run until it is decided. Branches run one
 * after another; a failed branch ends at that branch and the others continue.
 */
@Component
public class GraphRunner {

    private static final Logger log = LoggerFactory.getLogger(GraphRunner.class);
    private static final String WORKFLOW_DEFINITION_AGENT_ID = "workflow-definition";
    private static final Pattern REFERENCE = Pattern.compile("\\{\\{\\s*([^}\\s]+)\\s*}}");
    static final int OUTPUT_EVENT_CHARS = 1_900;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** A node that cannot complete; its branch ends, the rest of the run continues. */
    static final class NodeFailure extends RuntimeException {
        NodeFailure(String message) {
            super(message);
        }
    }

    private final AgentRunStore runStore;
    private final WorkflowAgentInvoker agentInvoker;
    private final AgentWorkflowProperties agentWorkflowProperties;
    private final AgentRunOutputs agentRunOutputs;
    private final RunCheckpoints checkpoints;
    private final WorkflowOrbRunner workflowOrbRunner;
    private final ApprovalGateCoordinator gateCoordinator;
    private final WorkflowRunScopes runScopes;
    private final GraphAgentPolicy policy;
    private final GraphExecutionProperties properties;

    public GraphRunner(AgentRunStore runStore, WorkflowAgentInvoker agentInvoker,
                       AgentWorkflowProperties agentWorkflowProperties, AgentRunOutputs agentRunOutputs,
                       RunCheckpoints checkpoints, WorkflowOrbRunner workflowOrbRunner,
                       ApprovalGateCoordinator gateCoordinator, WorkflowRunScopes runScopes, GraphAgentPolicy policy,
                       GraphExecutionProperties properties) {
        this.runStore = runStore;
        this.agentInvoker = agentInvoker;
        this.agentWorkflowProperties = agentWorkflowProperties;
        this.agentRunOutputs = agentRunOutputs;
        this.checkpoints = checkpoints;
        this.workflowOrbRunner = workflowOrbRunner;
        this.gateCoordinator = gateCoordinator;
        this.runScopes = runScopes;
        this.policy = policy;
        this.properties = properties;
    }

    /** Runs (or resumes) a graph run until it completes, parks at an approval node or an orb, or is cancelled. */
    public void run(PipelineState s) {
        GraphRunState g = s.graph();
        String runId = s.runId();
        try {
            if (!g.seeded()) {
                if (workflowOrbRunner.runOrbsAnchoredTo(s, null)) {
                    return;
                }
                g.frontier().add(new Token(g.model().inputNodeId(), null, null, false));
                g.setSeeded(true);
            }
            if (g.pendingDecision() != null && applyDecision(s, g)) {
                return;
            }
            while (!g.frontier().isEmpty()) {
                checkCancelled(runId);
                if (process(s, g, g.frontier().poll())) {
                    return;
                }
            }
            finish(s, g);
        } catch (CancellationException e) {
            completeRun(runId, RunStatuses.CANCELLED, null);
        } catch (Exception e) {
            log.error("Workflow graph run {} failed", runId, e);
            if (e instanceof DefinitionFileReadException definitionFailure) {
                runStore.recordEvent(runId, WORKFLOW_DEFINITION_AGENT_ID,
                        "Workflow definition file could not be read: " + definitionFailure.relativeName()
                                + " — " + definitionFailure.sanitisedReason(),
                        "FAILED", "");
            }
            completeRun(runId, RunStatuses.FAILED, RunFailureDiagnostics.summarise(e));
        }
    }

    // ---- token handling -------------------------------------------------------------------------------------

    /** @return true when the run parked (approval node or sequential orb) and the loop must stop. */
    private boolean process(PipelineState s, GraphRunState g, Token t) {
        GraphModel m = g.model();
        Node node = m.node(t.nodeId());
        Edge via = t.viaEdge() == null ? null : m.incoming(node.id()).stream()
                .filter(e -> e.id().equals(t.viaEdge())).findFirst().orElseThrow();
        boolean back = via != null && m.isBackEdge(via);
        if (back && t.skip()) {
            return false; // a loop that does not go round again
        }
        if (back) {
            resetWave(g, node.id());
        }
        if (via != null) {
            (t.skip() ? g.skipped() : g.delivered()).computeIfAbsent(node.id(), k -> new LinkedHashSet<>()).add(via.id());
        }
        if (via != null && !back) {
            if (g.waveRan().contains(node.id())) {
                return false;
            }
            Set<String> delivered = g.delivered().getOrDefault(node.id(), Set.of());
            boolean covered = covered(g, node, delivered);
            if (delivered.isEmpty()) {
                if (covered) {
                    skipNode(s, g, node);
                }
                return false;
            }
            if (node.joinAll() && !covered) {
                return false;
            }
        }
        g.waveRan().add(node.id());
        Set<String> deliveredEdges = new LinkedHashSet<>(g.delivered().getOrDefault(node.id(), Set.of()));
        g.delivered().remove(node.id());
        g.skipped().remove(node.id());
        return execute(s, g, node, deliveredEdges);
    }

    private static boolean covered(GraphRunState g, Node node, Set<String> delivered) {
        Set<String> skipped = g.skipped().getOrDefault(node.id(), Set.of());
        return g.model().forwardIncoming(node.id()).stream()
                .allMatch(e -> delivered.contains(e.id()) || skipped.contains(e.id()));
    }

    private static void resetWave(GraphRunState g, String nodeId) {
        List<String> nodes = new ArrayList<>(g.model().descendants(nodeId));
        nodes.add(nodeId);
        for (String id : nodes) {
            g.delivered().remove(id);
            g.skipped().remove(id);
            g.waveRan().remove(id);
        }
        // Dead-branch notices the previous round queued for the loop's nodes (e.g. the approval's untaken
        // "approved" port) are stale now: left in place they would skip the successors of the next round.
        g.frontier().removeIf(t -> t.skip() && nodes.contains(t.nodeId()));
    }

    /** A node none of whose inputs will ever deliver: skip it and let its successors learn that. */
    private void skipNode(PipelineState s, GraphRunState g, Node node) {
        g.waveRan().add(node.id());
        boolean failedUpstream = g.model().incoming(node.id()).stream().anyMatch(e -> g.tainted().contains(e.sourceNode()));
        if (failedUpstream) {
            g.tainted().add(node.id());
        }
        String key = node.id() + "#" + Math.max(1, g.iterationsOf(node.id()));
        runStore.recordEvent(s.runId(), key, failedUpstream
                ? "Skipped " + label(node) + ": an input failed" : "Skipped " + label(node) + ": its branch was not taken",
                "SKIPPED", "");
        g.delivered().remove(node.id());
        g.skipped().remove(node.id());
        pushSkips(g, node, key);
    }

    // ---- executing a node ------------------------------------------------------------------------------------

    private boolean execute(PipelineState s, GraphRunState g, Node node, Set<String> deliveredEdges) {
        String runId = s.runId();
        int limit = effectiveLimit(g.model());
        if (g.iterationsOf(node.id()) + 1 > limit) {
            String key = node.id() + "#" + (g.iterationsOf(node.id()) + 1);
            failNode(s, g, node, key, "Node " + label(node) + " exceeded the iteration limit of " + limit);
            return false;
        }
        String key = g.nextExecution(node.id());
        g.setSequence(g.sequence() + 1);
        try {
            switch (node.type()) {
                case "input" -> {
                    String text = s.spec().content() == null ? "" : s.spec().content();
                    // The workflow input is one text; every field the input node declares (e.g. the converter's
                    // "prompt") reads as that same text, next to the canonical {{input.text}}.
                    Map<String, String> inputFields = fields("text", text);
                    for (Map<String, Object> field : GraphModel.maps(node.config().get("fields"))) {
                        inputFields.putIfAbsent(String.valueOf(field.get("name")), text);
                    }
                    g.putOutput(node.id(), key, inputFields);
                    runStore.recordEvent(runId, key, "Workflow input received", "OK", "");
                    pushAll(g, node, key);
                }
                case "agent" -> executeAgent(s, g, node, key, deliveredEdges);
                case "condition" -> executeCondition(s, g, node, key);
                case "approval" -> {
                    return openApproval(s, g, node, key);
                }
                case "output" -> executeOutput(s, g, node, key);
                default -> throw new NodeFailure("Node type '" + node.type() + "' cannot be executed");
            }
        } catch (NodeFailure | AgentInvocationException | IllegalArgumentException e) {
            failNode(s, g, node, key, e.getMessage());
            return false;
        } catch (CancellationException e) {
            runStore.recordEvent(runId, key, label(node) + " stopped", "CANCELLED", "");
            throw e;
        }
        return workflowOrbRunner.runOrbsAnchoredTo(s, node.id());
    }

    private void executeAgent(PipelineState s, GraphRunState g, Node node, String key, Set<String> deliveredEdges) {
        String runId = s.runId();
        String agentRef = String.valueOf(node.config().get("agentRef"));
        AgentRef ref = AgentRef.parse(agentRef).orElseThrow(() -> new NodeFailure("Agent node " + label(node)
                + " has no catalog agent reference"));
        var denial = policy.denial(s, agentRef);
        if (denial.isPresent()) {
            throw new NodeFailure("Agent " + agentRef + " denied by policy: " + denial.get());
        }
        String feedback = reviewerFeedback(g, deliveredEdges);
        String previous = g.latest().containsKey(node.id()) && g.iterationsOf(node.id()) > 1
                ? g.outputs().get(g.latest().get(node.id())).get("text") : null;
        runStore.recordEvent(runId, key, feedback == null ? "Running agent " + agentRef
                : "Re-running agent " + agentRef + " with reviewer feedback", "RUNNING", "");
        String output = agentInvoker.invoke(ref, composeMessage(s, g, node, agentRef, feedback, previous),
                new WorkflowAgentInvoker.Invocation(runId, s.request().customerId(), s.request().startedBy(),
                        s.workflowScope()), observerFor(runId, key));
        output = output == null ? "" : output;
        g.putOutput(node.id(), key, fields("text", output));
        agentRunOutputs.record(runId, key, g.sequence(), output);
        runStore.recordEvent(runId, key, truncate(output, OUTPUT_EVENT_CHARS), "OK", "agent-output://" + key);
        checkpoints.afterAgent(s.workflowScope(), s.request().startedBy(), key, g.sequence(),
                g.model().nodes().size(), output).ifPresent(outcome -> runStore.recordEvent(runId, key, outcome, "OK", ""));
        pushAll(g, node, key);
    }

    private void executeCondition(PipelineState s, GraphRunState g, Node node, String key) {
        String chosen = null;
        String elseBranch = null;
        for (Map<String, Object> branch : GraphModel.maps(node.config().get("branches"))) {
            String id = String.valueOf(branch.get("id"));
            if (Boolean.TRUE.equals(branch.get("else"))) {
                elseBranch = id;
            } else if (chosen == null && ConditionEvaluator.evaluate(String.valueOf(branch.get("when")),
                    operand -> resolve(g, node, operand, Integer.MAX_VALUE))) {
                chosen = id;
            }
        }
        if (chosen == null) {
            chosen = elseBranch;
        }
        g.putOutput(node.id(), key, fields("branch", chosen == null ? "" : chosen));
        runStore.recordEvent(s.runId(), key, chosen == null ? label(node) + ": no branch matched"
                : label(node) + ": took branch " + chosen, "OK", "");
        pushPort(g, node, key, chosen);
    }

    private void executeOutput(PipelineState s, GraphRunState g, Node node, String key) {
        Object value = node.config().get("value");
        String text = value instanceof String template ? resolve(g, node, template, agentBudget() / 3)
                : value == null ? "" : JSON.writeValueAsString(value);
        g.putOutput(node.id(), key, fields("text", text));
        g.setOutputReached(true);
        runStore.recordEvent(s.runId(), key, "Workflow output reached", "OK", "");
    }

    /** Opens the approval gate of {@code node} and parks the run. */
    private boolean openApproval(PipelineState s, GraphRunState g, Node node, String key) {
        String prompt = resolve(g, node, String.valueOf(node.config().getOrDefault("prompt", "")), agentBudget() / 3);
        Object max = node.config().get("maxIterations");
        int maxFeedback = max instanceof Number n ? n.intValue() : 0;
        Map<String, String> pending = fields("decision", "");
        pending.put("respondedBy", "");
        pending.put("comment", "");
        g.putOutput(node.id(), key, pending);
        gateCoordinator.openAt(s, node.id(), key, maxFeedback > 0, maxFeedback, StageChangeReports.notApplicable(
                prompt.isBlank() ? "Approval needed at " + label(node) : prompt));
        return true;
    }

    /** Applies the decision an approver took on the open approval node. @return true when a following orb parked the run. */
    private boolean applyDecision(PipelineState s, GraphRunState g) {
        PendingDecision decision = g.pendingDecision();
        g.setPendingDecision(null);
        g.setOpenApprovalNode(null);
        Node node = g.model().node(decision.nodeId());
        String key = g.latest().get(node.id());
        Map<String, String> out = g.outputs().get(key);
        out.put("decision", decision.port());
        out.put("respondedBy", decision.actor() == null ? "" : decision.actor());
        out.put("comment", decision.comment() == null ? "" : decision.comment());
        runStore.recordEvent(s.runId(), key, label(node) + ": " + decision.port()
                + (decision.actor() == null ? "" : " by " + decision.actor()), "OK", "");
        pushPort(g, node, key, decision.port());
        return workflowOrbRunner.runOrbsAnchoredTo(s, node.id());
    }

    // ---- failures, tokens ------------------------------------------------------------------------------------

    private void failNode(PipelineState s, GraphRunState g, Node node, String key, String reason) {
        g.failedNodes().add(node.id());
        g.tainted().add(node.id());
        runStore.recordEvent(s.runId(), key, reason, "FAILED", "");
        pushSkips(g, node, key);
    }

    private static void pushAll(GraphRunState g, Node node, String key) {
        for (Edge edge : g.model().outgoing(node.id())) {
            g.frontier().add(new Token(edge.targetNode(), edge.id(), key, false));
        }
    }

    /** One real token along each edge leaving {@code port}, a skip token along every other edge. */
    private static void pushPort(GraphRunState g, Node node, String key, String port) {
        for (Edge edge : g.model().outgoing(node.id())) {
            g.frontier().add(new Token(edge.targetNode(), edge.id(), key, !java.util.Objects.equals(edge.sourcePort(), port)));
        }
    }

    private static void pushSkips(GraphRunState g, Node node, String key) {
        for (Edge edge : g.model().outgoing(node.id())) {
            g.frontier().add(new Token(edge.targetNode(), edge.id(), key, true));
        }
    }

    private void finish(PipelineState s, GraphRunState g) {
        if (g.failedNodes().isEmpty()) {
            completeRun(s.runId(), RunStatuses.COMPLETED, null);
        } else if (g.outputReached()) {
            completeRun(s.runId(), RunStatuses.COMPLETED_WITH_FAILURES, null);
        } else {
            completeRun(s.runId(), RunStatuses.FAILED, "Graph node(s) failed: " + String.join(", ", g.failedNodes()));
        }
    }

    // ---- messages and references ----------------------------------------------------------------------------

    /** The reviewer's comment when this execution is a re-run through an approval node's {@code changes} port. */
    private static String reviewerFeedback(GraphRunState g, Set<String> deliveredEdges) {
        for (Node node : g.model().nodes()) {
            for (Edge edge : g.model().outgoing(node.id())) {
                if (deliveredEdges.contains(edge.id()) && "approval".equals(node.type()) && "changes".equals(edge.sourcePort())) {
                    String comment = g.latestField(node.id(), "comment");
                    return comment == null || comment.isBlank() ? null : comment;
                }
            }
        }
        return null;
    }

    private String composeMessage(PipelineState s, GraphRunState g, Node node, String agentRef, String feedback, String previous) {
        int budget = agentBudget();
        String tail = feedback == null ? "" : "\n# Reviewer feedback on your previous output\n" + truncate(feedback, budget / 6)
                + (previous == null ? "" : "\n\n# Your previous output\n" + truncate(previous, budget / 6));
        String prompt = String.valueOf(node.config().getOrDefault("prompt", ""));
        if (!prompt.isBlank()) {
            return resolve(g, node, prompt, budget / 3) + (tail.isEmpty() ? "" : "\n" + tail);
        }
        String input = s.spec().content() == null ? "" : s.spec().content();
        var head = new StringBuilder("# Workflow input\n").append(truncate(input, budget / 3)).append("\n");
        int remaining = budget - head.length() - tail.length();
        List<String> sections = new ArrayList<>();
        List<String> keys = new ArrayList<>(g.outputs().keySet());
        java.util.Collections.reverse(keys);
        for (String k : keys) {
            String nodeId = k.substring(0, k.lastIndexOf('#'));
            Node other = g.model().node(nodeId);
            if (!"agent".equals(other.type()) || nodeId.equals(node.id()) || !k.equals(g.latest().get(nodeId))
                    || !g.model().hasPath(nodeId, node.id())) {
                continue;
            }
            String section = "\n# Output of " + other.config().get("agentRef") + "\n" + g.outputs().get(k).get("text") + "\n";
            if (section.length() > remaining) {
                break;
            }
            sections.add(0, section);
            remaining -= section.length();
        }
        return head + String.join("", sections) + tail;
    }

    /** Substitutes {@code {{node.field}}} and {@code {{$vars.name}}}; an unresolved reference fails the node by name. */
    private String resolve(GraphRunState g, Node node, String template, int maxChars) {
        Matcher matcher = REFERENCE.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String reference = matcher.group(1);
            int dot = reference.indexOf('.');
            String owner = dot < 0 ? reference : reference.substring(0, dot);
            String field = dot < 0 ? "" : reference.substring(dot + 1);
            String value;
            if ("$vars".equals(owner)) {
                Object variable = g.model().variables().get(field);
                value = variable == null ? null : String.valueOf(variable);
            } else {
                value = g.latestField(owner, field);
            }
            if (value == null) {
                throw new NodeFailure("Node " + label(node) + " references {{" + reference + "}}, which is not available"
                        + ("$vars".equals(owner) ? " (no default for that variable)" : " (node '" + owner + "' has not produced it)"));
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(truncate(value, maxChars)));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private int agentBudget() {
        return agentWorkflowProperties.getMaxMessageChars();
    }

    private int effectiveLimit(GraphModel m) {
        int ceiling = properties.getMaxIterationsCeiling();
        return m.maxIterations() > 0 ? Math.min(m.maxIterations(), ceiling) : ceiling;
    }

    private static Map<String, String> fields(String name, String value) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put(name, value);
        return fields;
    }

    private static String label(Node node) {
        return "'" + node.id() + "'";
    }

    private static String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, Math.max(0, max - 15)) + "… [truncated]";
    }

    private AgentRunObserver observerFor(String runId, String key) {
        return new AgentRunObserver() {
            @Override
            public boolean stopRequested() {
                return runStore.isCancelled(runId);
            }

            @Override
            public void stopping(String message) {
                runStore.recordEvent(runId, key, message, "STOPPING", "");
            }
        };
    }

    private void checkCancelled(String runId) {
        if (runStore.isCancelled(runId)) {
            throw new CancellationException("Run cancelled: " + runId);
        }
    }

    private void completeRun(String runId, String status, String failureSummary) {
        runScopes.remove(runId);
        runStore.setStatus(runId, status, failureSummary);
    }
}
