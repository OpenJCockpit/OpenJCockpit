package nl.metafactory.agents.graph;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds graph documents for the interpreter tests. */
final class GraphFixtures {

    private final List<Map<String, Object>> nodes = new ArrayList<>();
    private final List<Map<String, Object>> edges = new ArrayList<>();
    private final Map<String, Object> graph = new LinkedHashMap<>();

    GraphFixtures() {
        graph.put("nodes", nodes);
        graph.put("edges", edges);
    }

    static GraphFixtures graph() {
        return new GraphFixtures().input();
    }

    GraphFixtures input() {
        return node("input", "input", Map.of("fields", List.of(Map.of("name", "prompt", "type", "string"))), null);
    }

    GraphFixtures agent(String id, String ref) {
        return agent(id, ref, "", null);
    }

    GraphFixtures agent(String id, String ref, String prompt, String join) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("agentRef", ref);
        config.put("prompt", prompt);
        config.put("tools", List.of());
        config.put("maxSteps", 10);
        return node(id, "agent", config, join);
    }

    GraphFixtures condition(String id, Map<String, Object>... branches) {
        return node(id, "condition", Map.of("branches", List.of(branches)), null);
    }

    static Map<String, Object> when(String id, String when) {
        return Map.of("id", id, "when", when);
    }

    static Map<String, Object> otherwise(String id) {
        return Map.of("id", id, "else", true);
    }

    GraphFixtures approval(String id, String prompt, Integer maxIterations) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("prompt", prompt);
        if (maxIterations != null) {
            config.put("maxIterations", maxIterations);
        }
        return node(id, "approval", config, null);
    }

    GraphFixtures output(String id, Object value) {
        return node(id, "output", Map.of("value", value), null);
    }

    GraphFixtures output(String id, Object value, String join) {
        return node(id, "output", Map.of("value", value), join);
    }

    GraphFixtures node(String id, String type, Map<String, Object> config, String join) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", id);
        node.put("type", type);
        node.put("config", config);
        if (join != null) {
            node.put("join", join);
        }
        nodes.add(node);
        return this;
    }

    GraphFixtures edge(String source, String target) {
        return edge(source, null, target);
    }

    GraphFixtures edge(String source, String port, String target) {
        Map<String, Object> from = new LinkedHashMap<>();
        from.put("node", source);
        if (port != null) {
            from.put("port", port);
        }
        Map<String, Object> edge = new LinkedHashMap<>();
        edge.put("id", "e_" + source + "_" + (port == null ? "" : port + "_") + target);
        edge.put("source", from);
        edge.put("target", Map.of("node", target));
        edges.add(edge);
        return this;
    }

    GraphFixtures maxIterations(int max) {
        graph.put("settings", Map.of("maxIterations", max));
        return this;
    }

    GraphFixtures variable(String name, Object value) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> variables = (List<Map<String, Object>>) graph.computeIfAbsent("variables", k -> new ArrayList<>());
        variables.add(Map.of("name", name, "type", "string", "default", value));
        return this;
    }

    Map<String, Object> build() {
        return graph;
    }
}
