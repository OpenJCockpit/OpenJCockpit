package nl.metafactory.agents.workflow;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import nl.metafactory.agents.workflow.agents.AgentRef;
import nl.metafactory.agents.workflow.agents.AgentReferenceCheck;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Server-side validation of a graph document (workflow-graph-backend-spec section 6): the designer's
 * JSON Schema first, then the structural checks the schema cannot express. Returns problems rather
 * than throwing so the migration and the import path can report them; {@link #requireValid} is the
 * throwing form for write endpoints.
 *
 * <p>{@code workflow.schema.json} is a copy of the designer core's generated schema; the core's own
 * test pins that file byte for byte, so refresh this copy when it changes.
 */
@Component
public class WorkflowGraphValidator {

    static final String SCHEMA_RESOURCE = "workflow-graph/workflow.schema.json";
    private static final Pattern REFERENCE = Pattern.compile("\\{\\{\\s*([^}\\s.]+)[^}]*}}");

    private final Schema schema;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final AgentReferenceCheck agentReferenceCheck;

    @Autowired
    public WorkflowGraphValidator(AgentReferenceCheck agentReferenceCheck) throws IOException {
        this(agentReferenceCheck, SCHEMA_RESOURCE);
    }

    WorkflowGraphValidator(AgentReferenceCheck agentReferenceCheck, String schemaResource) throws IOException {
        this.agentReferenceCheck = agentReferenceCheck;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(schemaResource)) {
            if (in == null) {
                throw new IllegalStateException("Graph schema missing on classpath: " + schemaResource);
            }
            this.schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                    .getSchema(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    public void requireValid(Map<String, Object> graph) {
        List<String> problems = problems(graph);
        if (!problems.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid workflow graph: " + String.join("; ", problems));
        }
    }

    /** Empty when the graph is valid. Schema problems short-circuit the structural checks. */
    public List<String> problems(Map<String, Object> graph) {
        if (graph == null || graph.isEmpty()) {
            return List.of("The graph document is empty.");
        }
        List<String> schemaProblems = schemaProblems(graph);
        if (!schemaProblems.isEmpty()) {
            return schemaProblems;
        }
        List<String> problems = new ArrayList<>();
        Map<String, Map<String, Object>> nodes = nodesById(graph, problems);
        checkEdges(graph, nodes, problems);
        checkAgents(nodes, problems);
        checkReachable(graph, nodes, problems);
        checkReferences(nodes, problems);
        checkExecutable(graph, nodes, problems);
        return problems;
    }

    /** Only the executable rule set, for the start path: why this graph cannot run, empty when it can. */
    public static List<String> executableProblems(Map<String, Object> graph) {
        List<String> problems = new ArrayList<>();
        checkExecutable(graph, nodesById(graph, problems), problems);
        return problems;
    }

    /** The node types graph execution v1 runs (graph-execution spec section 3). */
    static final Set<String> EXECUTABLE_TYPES = Set.of("input", "agent", "condition", "approval", "output");

    /**
     * The "v1 executable" rule set: a graph that can never run is rejected when it is saved or imported rather
     * than stored. Only node types the interpreter executes, exactly one input, a single comparison per
     * condition branch. A loop's bound is the designer's rule ({@code graph.cycle-no-limit}); the interpreter
     * additionally caps every node at the server-side ceiling, so an unbounded loop can never spin.
     */
    private static void checkExecutable(Map<String, Object> graph, Map<String, Map<String, Object>> nodes, List<String> problems) {
        long inputs = 0;
        for (Map<String, Object> node : nodes.values()) {
            String type = String.valueOf(node.get("type"));
            if (!EXECUTABLE_TYPES.contains(type)) {
                problems.add("Node '" + node.get("id") + "' has type '" + type + "', which the runner cannot execute yet.");
            }
            if ("input".equals(type)) {
                inputs++;
            }
            if ("condition".equals(type)) {
                for (Map<String, Object> branch : maps(map(node.get("config")).get("branches"))) {
                    if (!Boolean.TRUE.equals(branch.get("else"))) {
                        String problem = nl.metafactory.agents.graph.ConditionEvaluator
                                .parse(String.valueOf(branch.get("when"))).problem();
                        if (problem != null) {
                            problems.add("Condition '" + node.get("id") + "' branch '" + branch.get("id") + "': " + problem);
                        }
                    }
                }
            }
        }
        if (inputs != 1) {
            problems.add("A workflow needs exactly one input node, found " + inputs + ".");
        }
    }

    /** The designer's JSON Schema alone, so shared example documents can be checked without a live catalog. */
    List<String> schemaProblems(Map<String, Object> graph) {
        return schema.validate(mapper.writeValueAsString(graph), InputFormat.JSON).stream()
                .map(error -> error.getMessage())
                .toList();
    }

    private static Map<String, Map<String, Object>> nodesById(Map<String, Object> graph, List<String> problems) {
        Map<String, Map<String, Object>> nodes = new HashMap<>();
        for (Map<String, Object> node : maps(graph.get("nodes"))) {
            String id = String.valueOf(node.get("id"));
            if (nodes.put(id, node) != null) {
                problems.add("Duplicate node id '" + id + "'.");
            }
        }
        return nodes;
    }

    private static void checkEdges(Map<String, Object> graph, Map<String, Map<String, Object>> nodes, List<String> problems) {
        for (Map<String, Object> edge : maps(graph.get("edges"))) {
            for (String end : List.of("source", "target")) {
                String node = String.valueOf(map(edge.get(end)).get("node"));
                if (!nodes.containsKey(node)) {
                    problems.add("Edge '" + edge.get("id") + "' has an unknown " + end + " node '" + node + "'.");
                }
            }
        }
    }

    private void checkAgents(Map<String, Map<String, Object>> nodes, List<String> problems) {
        int agents = 0;
        for (Map<String, Object> node : nodes.values()) {
            if (!"agent".equals(node.get("type"))) {
                continue;
            }
            agents++;
            String ref = String.valueOf(map(node.get("config")).get("agentRef"));
            var parsed = AgentRef.parse(ref);
            if (parsed.isEmpty()) {
                problems.add("Agent node '" + node.get("id") + "' needs a catalog agent reference, got '" + ref + "'.");
            } else {
                agentReferenceCheck.problem(parsed.get())
                        .ifPresent(problem -> problems.add("Agent node '" + node.get("id") + "': " + problem));
            }
        }
        if (agents == 0) {
            problems.add("A workflow needs at least one agent node.");
        }
    }

    /** Every node must be reachable from an input node, following edges in either port. */
    private static void checkReachable(Map<String, Object> graph, Map<String, Map<String, Object>> nodes, List<String> problems) {
        Map<String, List<String>> next = new HashMap<>();
        for (Map<String, Object> edge : maps(graph.get("edges"))) {
            next.computeIfAbsent(String.valueOf(map(edge.get("source")).get("node")), k -> new ArrayList<>())
                    .add(String.valueOf(map(edge.get("target")).get("node")));
        }
        Set<String> reached = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        nodes.values().stream().filter(n -> "input".equals(n.get("type"))).forEach(n -> queue.add(String.valueOf(n.get("id"))));
        while (!queue.isEmpty()) {
            String id = queue.poll();
            if (reached.add(id)) {
                queue.addAll(next.getOrDefault(id, List.of()));
            }
        }
        nodes.keySet().stream().filter(id -> !reached.contains(id)).sorted()
                .forEach(id -> problems.add("Node '" + id + "' is not reachable from an input node."));
    }

    /** {@code {{node.path}}} must name an existing node; {@code {{$vars.x}}} style references are not checked here. */
    private static void checkReferences(Map<String, Map<String, Object>> nodes, List<String> problems) {
        for (Map<String, Object> node : nodes.values()) {
            List<String> strings = new ArrayList<>();
            collectStrings(node.get("config"), strings);
            for (String text : strings) {
                Matcher m = REFERENCE.matcher(text);
                while (m.find()) {
                    String target = m.group(1);
                    if (!target.startsWith("$") && !nodes.containsKey(target)) {
                        problems.add("Node '" + node.get("id") + "' references unknown node '" + target + "'.");
                    }
                }
            }
        }
    }

    private static void collectStrings(Object value, List<String> out) {
        if (value instanceof String s) {
            out.add(s);
        } else if (value instanceof Map<?, ?> m) {
            m.values().forEach(v -> collectStrings(v, out));
        } else if (value instanceof Collection<?> c) {
            c.forEach(v -> collectStrings(v, out));
        }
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
