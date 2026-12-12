package nl.metafactory.agents.graph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable, parsed view of a graph document for the interpreter (graph-execution spec section 5).
 * Edges keep the order in which they are stored, which is the deterministic fan-out order (section 5.3).
 * Pure, no I/O; the document is validated before it gets here.
 */
public final class GraphModel {

    public record Node(String id, String type, boolean joinAll, Map<String, Object> config) {
    }

    public record Edge(String id, String sourceNode, String sourcePort, String targetNode) {
    }

    private final Map<String, Node> nodes = new LinkedHashMap<>();
    private final List<Edge> edges = new ArrayList<>();
    private final Map<String, List<Edge>> outgoing = new LinkedHashMap<>();
    private final Map<String, List<Edge>> incoming = new LinkedHashMap<>();
    private final int maxIterations;
    private final Map<String, Object> variables = new LinkedHashMap<>();

    private GraphModel(Map<String, Object> graph) {
        for (Map<String, Object> node : maps(graph.get("nodes"))) {
            String id = String.valueOf(node.get("id"));
            nodes.put(id, new Node(id, String.valueOf(node.get("type")), "all".equals(node.get("join")),
                    map(node.get("config"))));
        }
        int edgeIndex = 0;
        for (Map<String, Object> raw : maps(graph.get("edges"))) {
            Map<String, Object> source = map(raw.get("source"));
            Object port = source.get("port");
            Object id = raw.get("id");
            Edge edge = new Edge(id == null ? "edge" + edgeIndex : String.valueOf(id), String.valueOf(source.get("node")),
                    port == null ? null : String.valueOf(port), String.valueOf(map(raw.get("target")).get("node")));
            edgeIndex++;
            edges.add(edge);
            outgoing.computeIfAbsent(edge.sourceNode(), k -> new ArrayList<>()).add(edge);
            incoming.computeIfAbsent(edge.targetNode(), k -> new ArrayList<>()).add(edge);
        }
        Object max = map(graph.get("settings")).get("maxIterations");
        maxIterations = max instanceof Number n ? n.intValue() : 0;
        for (Map<String, Object> variable : maps(graph.get("variables"))) {
            if (variable.get("default") != null) {
                variables.put(String.valueOf(variable.get("name")), variable.get("default"));
            }
        }
    }

    public static GraphModel parse(Map<String, Object> graph) {
        return new GraphModel(graph);
    }

    public Node node(String id) {
        return nodes.get(id);
    }

    public Collection<Node> nodes() {
        return nodes.values();
    }

    public List<Edge> outgoing(String nodeId) {
        return outgoing.getOrDefault(nodeId, List.of());
    }

    public List<Edge> incoming(String nodeId) {
        return incoming.getOrDefault(nodeId, List.of());
    }

    /** The graph's {@code settings.maxIterations}, or 0 when unset. */
    public int maxIterations() {
        return maxIterations;
    }

    public Map<String, Object> variables() {
        return variables;
    }

    private final Map<String, java.util.Set<String>> reachableCache = new java.util.HashMap<>();

    /** Every node reachable from {@code nodeId} by following edges, not counting {@code nodeId} itself unless it is on a cycle. */
    public java.util.Set<String> descendants(String nodeId) {
        return reachableCache.computeIfAbsent(nodeId, id -> {
            java.util.Set<String> seen = new java.util.LinkedHashSet<>();
            java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
            outgoing(id).forEach(e -> queue.add(e.targetNode()));
            while (!queue.isEmpty()) {
                String next = queue.poll();
                if (seen.add(next)) {
                    outgoing(next).forEach(e -> queue.add(e.targetNode()));
                }
            }
            return seen;
        });
    }

    private java.util.Set<String> backEdgeIds;

    /**
     * True when the edge closes a cycle: walking the graph depth first from the input node in saved edge order, it
     * leads back to a node still on the current path (a loop-back or self edge). Deterministic, and in a loop only the
     * edge that returns to the loop's entry counts, not the edges that run along it.
     */
    public boolean isBackEdge(Edge edge) {
        if (backEdgeIds == null) {
            backEdgeIds = new java.util.HashSet<>();
            String input = inputNodeId();
            if (input != null) {
                walk(input, new java.util.HashSet<>(), new java.util.HashSet<>());
            }
        }
        return backEdgeIds.contains(edge.id());
    }

    private void walk(String nodeId, java.util.Set<String> onPath, java.util.Set<String> done) {
        onPath.add(nodeId);
        for (Edge edge : outgoing(nodeId)) {
            if (onPath.contains(edge.targetNode())) {
                backEdgeIds.add(edge.id());
            } else if (!done.contains(edge.targetNode())) {
                walk(edge.targetNode(), onPath, done);
            }
        }
        onPath.remove(nodeId);
        done.add(nodeId);
    }

    /** The incoming edges a join waits for: those that do not close a cycle. */
    public List<Edge> forwardIncoming(String nodeId) {
        return incoming(nodeId).stream().filter(e -> !isBackEdge(e)).toList();
    }

    /** True when {@code ancestor} has a path to {@code node}. */
    public boolean hasPath(String ancestor, String node) {
        return descendants(ancestor).contains(node);
    }

    /** The single input node's id, or null when there is none. */
    public String inputNodeId() {
        return nodes.values().stream().filter(n -> "input".equals(n.type())).map(Node::id).findFirst().orElse(null);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    static List<Map<String, Object>> maps(Object value) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (value instanceof Collection<?> c) {
            c.forEach(item -> out.add(map(item)));
        }
        return out;
    }
}
