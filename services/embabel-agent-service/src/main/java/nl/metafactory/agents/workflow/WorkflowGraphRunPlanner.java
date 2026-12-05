package nl.metafactory.agents.workflow;

import nl.metafactory.agents.approval.model.ApprovalGateConfig;
import nl.metafactory.agents.workflow.agents.AgentRef;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Stage 1 of graph execution (ADR 002, workflow-graph-backend-spec section 7): derives the ordered
 * agent list and the approval gate the existing run loop understands from a graph document. Pure, no I/O.
 *
 * <p>The only executable shape is a chain plus the approval feedback loop:
 * {@code input -> agent -> ... -> [approval --approved--> ] agent -> ... -> output}, where the
 * approval node follows an agent and may loop back to it through its {@code changes} port. Anything
 * else (branches, joins, other cycles, node types the runner has no stage for) yields an
 * {@link RunPlan#unsupported(String) unsupported} plan with a reason, which the caller turns into a
 * blocked start. Stage 2 (a graph interpreter) replaces this.
 */
public final class WorkflowGraphRunPlanner {

    /** Reported when the graph has no agent node at all; the caller maps it to the existing "no agents linked" start block. */
    public static final String NO_AGENTS = "it has no agent nodes";

    private static final String APPROVED = "approved";
    private static final String REJECTED = "rejected";
    private static final String CHANGES = "changes";

    private WorkflowGraphRunPlanner() {
    }

    /**
     * @param agentIds          catalog agent references in execution order; empty when unsupported
     * @param approvalGate      the gate derived from the approval node, or {@code null} when the graph has none
     * @param unsupportedReason why the graph cannot run yet, or {@code null} when it can
     */
    public record RunPlan(List<String> agentIds, ApprovalGateConfig approvalGate, String unsupportedReason) {
        public boolean executable() {
            return unsupportedReason == null;
        }

        static RunPlan unsupported(String reason) {
            return new RunPlan(List.of(), null, reason);
        }
    }

    private record Edge(String port, String target) {
    }

    public static RunPlan plan(Map<String, Object> graph) {
        Map<String, Map<String, Object>> nodes = new HashMap<>();
        for (Map<String, Object> node : maps(graph == null ? null : graph.get("nodes"))) {
            nodes.put(String.valueOf(node.get("id")), node);
        }
        Map<String, List<Edge>> outgoing = new HashMap<>();
        for (Map<String, Object> edge : maps(graph == null ? null : graph.get("edges"))) {
            Map<String, Object> source = map(edge.get("source"));
            Object port = source.get("port");
            outgoing.computeIfAbsent(String.valueOf(source.get("node")), k -> new ArrayList<>())
                    .add(new Edge(port == null ? null : String.valueOf(port),
                            String.valueOf(map(edge.get("target")).get("node"))));
        }

        String start = null;
        int approvals = 0;
        int outputs = 0;
        for (Map<String, Object> node : nodes.values()) {
            String type = String.valueOf(node.get("type"));
            switch (type) {
                case "input" -> {
                    if (start != null) {
                        return RunPlan.unsupported("it has more than one input node");
                    }
                    start = String.valueOf(node.get("id"));
                }
                case "agent" -> { }
                case "approval" -> approvals++;
                case "output" -> outputs++;
                default -> {
                    return RunPlan.unsupported("node '" + node.get("id") + "' has type '" + type
                            + "', which the runner cannot execute yet");
                }
            }
        }
        if (start == null) {
            return RunPlan.unsupported("it has no input node");
        }
        if (approvals > 1) {
            return RunPlan.unsupported("it has more than one approval node");
        }
        if (outputs != 1) {
            return RunPlan.unsupported("it needs exactly one output node");
        }
        return walk(start, nodes, outgoing);
    }

    /** Every catalog agent reference on an agent node of the graph, in node order, whatever the graph's shape. */
    public static List<String> agentRefs(Map<String, Object> graph) {
        List<String> refs = new ArrayList<>();
        for (Map<String, Object> node : maps(graph == null ? null : graph.get("nodes"))) {
            if ("agent".equals(String.valueOf(node.get("type")))) {
                String ref = String.valueOf(map(node.get("config")).get("agentRef"));
                if (AgentRef.isRef(ref)) {
                    refs.add(ref);
                }
            }
        }
        return refs;
    }

    private static RunPlan walk(String start, Map<String, Map<String, Object>> nodes, Map<String, List<Edge>> outgoing) {
        List<String> agentIds = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        ApprovalGateConfig gate = null;
        String previousAgentNode = null;
        String current = start;
        while (current != null) {
            if (!visited.add(current)) {
                return RunPlan.unsupported("it contains a cycle other than the approval feedback loop");
            }
            Map<String, Object> node = nodes.get(current);
            if (node == null) {
                return RunPlan.unsupported("an edge points at the unknown node '" + current + "'");
            }
            String type = String.valueOf(node.get("type"));
            List<Edge> outs = outgoing.getOrDefault(current, List.of());
            if ("output".equals(type)) {
                if (!outs.isEmpty()) {
                    return RunPlan.unsupported("the output node '" + current + "' has outgoing edges");
                }
                current = null;
            } else if ("approval".equals(type)) {
                if (previousAgentNode == null) {
                    return RunPlan.unsupported("the approval node '" + current + "' does not follow an agent node");
                }
                String next = null;
                for (Edge edge : outs) {
                    if (APPROVED.equals(edge.port()) && next == null) {
                        next = edge.target();
                    } else if (CHANGES.equals(edge.port()) && edge.target().equals(previousAgentNode)) {
                        continue;
                    } else if (REJECTED.equals(edge.port())) {
                        return RunPlan.unsupported("the 'rejected' port of '" + current
                                + "' is connected; rejection ends the run today");
                    } else {
                        return RunPlan.unsupported("the approval node '" + current
                                + "' branches somewhere other than forward on 'approved' or back to the reviewed agent on 'changes'");
                    }
                }
                if (next == null) {
                    return RunPlan.unsupported("the 'approved' port of '" + current + "' is not connected");
                }
                gate = new ApprovalGateConfig(true, agentIds.get(agentIds.size() - 1));
                current = next;
            } else {
                if ("agent".equals(type)) {
                    String ref = String.valueOf(map(node.get("config")).get("agentRef"));
                    if (!AgentRef.isRef(ref)) {
                        return RunPlan.unsupported("agent node '" + current + "' has no catalog agent reference");
                    }
                    if (agentIds.contains(ref)) {
                        return RunPlan.unsupported("agent '" + ref + "' is used more than once; the runner allows an agent once per workflow");
                    }
                    agentIds.add(ref);
                    previousAgentNode = current;
                }
                if (outs.size() != 1) {
                    return RunPlan.unsupported(outs.isEmpty()
                            ? "node '" + current + "' does not lead to the output node"
                            : "node '" + current + "' branches into " + outs.size() + " paths");
                }
                current = outs.get(0).target();
            }
        }
        if (visited.size() != nodes.size()) {
            return RunPlan.unsupported("some nodes are not on the single path from input to output");
        }
        if (agentIds.isEmpty()) {
            return RunPlan.unsupported(NO_AGENTS);
        }
        return new RunPlan(List.copyOf(agentIds), gate, null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static List<Map<String, Object>> maps(Object value) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (value instanceof Collection<?> c) {
            c.forEach(item -> out.add(map(item)));
        }
        return out;
    }
}
