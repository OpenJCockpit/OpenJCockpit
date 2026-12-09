package nl.metafactory.aicontrol.controltower.domain;

import nl.metafactory.aicontrol.model.DiscoverySpecStatus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;

/**
 * Pure domain rules for spec dependencies: every edge is a prerequisite, never a mere association. Validates
 * that the graph is a DAG (no unknown, self, repeated or cyclic dependencies), orders it topologically with
 * Kahn's algorithm (ties keep the input order) and marks the ready nodes: APPROVED with every dependency DONE.
 */
public final class DependencyGraph {

    /** A spec as the graph sees it. */
    public record Node(UUID id, String title, DiscoverySpecStatus status, List<UUID> dependsOn) {

        public static Node of(DiscoverySpec spec) {
            return new Node(spec.getId(), spec.getTitle(), spec.getStatus(), spec.getDependsOn());
        }
    }

    public record GraphNode(UUID id, String title, DiscoverySpecStatus status, List<UUID> dependsOn,
                            boolean ready) {
    }

    public record Graph(List<GraphNode> nodes, List<UUID> topologicalOrder) {
    }

    private DependencyGraph() {
    }

    /** @throws IllegalArgumentException when the nodes do not form a valid DAG */
    public static Graph of(List<Node> nodes) {
        Map<UUID, Integer> index = new LinkedHashMap<>();
        for (Node node : nodes) {
            if (index.putIfAbsent(node.id(), index.size()) != null) {
                throw new IllegalArgumentException("Duplicate spec ID: " + node.id());
            }
        }
        int[] indegree = new int[nodes.size()];
        Map<Integer, List<Integer>> next = new HashMap<>();
        for (Node node : nodes) {
            Set<UUID> seen = new HashSet<>();
            int self = index.get(node.id());
            for (UUID dependency : node.dependsOn()) {
                Integer from = index.get(dependency);
                if (from == null) {
                    throw new IllegalArgumentException("Unknown dependency: " + dependency);
                }
                if (from == self) {
                    throw new IllegalArgumentException("Self dependency: " + dependency);
                }
                if (!seen.add(dependency)) {
                    throw new IllegalArgumentException("Repeated dependency: " + dependency);
                }
                indegree[self]++;
                next.computeIfAbsent(from, key -> new ArrayList<>()).add(self);
            }
        }
        PriorityQueue<Integer> ready = new PriorityQueue<>();
        for (int i = 0; i < indegree.length; i++) {
            if (indegree[i] == 0) {
                ready.add(i);
            }
        }
        List<UUID> order = new ArrayList<>();
        while (!ready.isEmpty()) {
            int current = ready.remove();
            order.add(nodes.get(current).id());
            for (int child : next.getOrDefault(current, List.of())) {
                if (--indegree[child] == 0) {
                    ready.add(child);
                }
            }
        }
        if (order.size() != nodes.size()) {
            throw new IllegalArgumentException("Dependency cycle detected");
        }
        List<GraphNode> graphNodes = nodes.stream().map(node -> new GraphNode(node.id(), node.title(),
                node.status(), node.dependsOn(), node.status() == DiscoverySpecStatus.APPROVED
                && node.dependsOn().stream().allMatch(dependency ->
                        nodes.get(index.get(dependency)).status() == DiscoverySpecStatus.DONE))).toList();
        return new Graph(graphNodes, List.copyOf(order));
    }
}
