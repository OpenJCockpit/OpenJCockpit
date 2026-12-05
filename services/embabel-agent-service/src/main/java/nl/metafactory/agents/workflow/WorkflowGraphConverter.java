package nl.metafactory.agents.workflow;

import nl.metafactory.agents.config.ApprovalGateProperties;
import nl.metafactory.agents.workflow.agents.AgentRef;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import nl.metafactory.agents.workflow.model.WorkflowGraphStatus;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure conversion of a linear workflow (ordered {@code agentIds} plus an optional approval gate)
 * into the designer's node-and-edge document (workflow-graph-backend-spec section 4). No I/O.
 *
 * <p>Shape for agents {@code [A, B, C]} with the gate on {@code B}:
 * {@code input -> A -> B -> approval --approved--> C -> output}, plus {@code approval --changes--> B}
 * (the feedback loop, decision D3). Node ids are positional ({@code agent_1}, ...) so renaming an
 * agent never changes them; underscores because the schema's node-id pattern forbids hyphens.
 *
 * <p>Conversion never throws and never drops data: anything it cannot represent faithfully is a
 * warning, and the caller marks the workflow {@link WorkflowGraphStatus#NEEDS_ATTENTION} (D5).
 */
@Component
public class WorkflowGraphConverter {

    /** The designer's {@code LATEST_SCHEMA_VERSION}; the byte-for-byte schema test pins it. */
    static final int SCHEMA_VERSION = 2;

    private final int feedbackIterations;

    public WorkflowGraphConverter(ApprovalGateProperties approvalGateProperties) {
        this.feedbackIterations = approvalGateProperties.getMaxFeedbackIterations();
    }

    public record ConversionResult(Map<String, Object> graph, List<String> warnings) {
        public WorkflowGraphStatus status() {
            return warnings.isEmpty() ? WorkflowGraphStatus.CONVERTED : WorkflowGraphStatus.NEEDS_ATTENTION;
        }
    }

    /**
     * Idempotent: a definition that already carries a graph is returned unchanged. Otherwise the
     * linear fields are kept as they are and the graph and its status are added.
     */
    public WorkflowDefinition convert(WorkflowDefinition definition) {
        if (hasGraph(definition)) {
            return definition;
        }
        ConversionResult result = fromLinear(definition);
        return definition.withGraph(result.graph(), result.status());
    }

    public static boolean hasGraph(WorkflowDefinition definition) {
        return definition.graph() != null && !definition.graph().isEmpty();
    }

    public ConversionResult fromLinear(WorkflowDefinition definition) {
        List<String> warnings = new ArrayList<>();
        List<String> agents = usableAgents(definition, warnings);
        int gatePosition = gatePosition(definition, agents, warnings);

        List<Map<String, Object>> nodes = new ArrayList<>();
        List<Map<String, Object>> edges = new ArrayList<>();
        nodes.add(inputNode(definition));
        String previous = "input";
        String previousPort = null;
        for (int i = 0; i < agents.size(); i++) {
            int position = i + 1;
            String nodeId = "agent_" + position;
            nodes.add(agentNode(nodeId, agents.get(i), i == 0 ? "{{input.prompt}}" : "{{agent_" + i + ".text}}"));
            edges.add(edge(previous, previousPort, nodeId));
            previous = nodeId;
            previousPort = null;
            if (position == gatePosition) {
                nodes.add(approvalNode(agents.get(i)));
                edges.add(edge(nodeId, null, "approval"));
                edges.add(edge("approval", "changes", nodeId));
                previous = "approval";
                previousPort = "approved";
            }
        }
        nodes.add(outputNode(agents.isEmpty() ? "{{input.prompt}}" : "{{agent_" + agents.size() + ".text}}"));
        edges.add(edge(previous, previousPort, "output"));

        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("schemaVersion", SCHEMA_VERSION);
        graph.put("id", definition.id());
        graph.put("name", definition.name() == null || definition.name().isBlank() ? "Workflow" : definition.name());
        if (definition.description() != null && !definition.description().isBlank()) {
            graph.put("description", definition.description());
        }
        graph.put("nodes", nodes);
        graph.put("edges", edges);
        return new ConversionResult(graph, List.copyOf(warnings));
    }

    /** Catalog refs only, in order; anything else cannot become an agent node and is reported. */
    private static List<String> usableAgents(WorkflowDefinition definition, List<String> warnings) {
        List<String> agents = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String key : definition.agentIds() == null ? List.<String>of() : definition.agentIds()) {
            if (!AgentRef.isRef(key)) {
                warnings.add("Agent '" + key + "' is not a catalog agent reference and was left out of the graph.");
                continue;
            }
            if (!seen.add(key)) {
                warnings.add("Agent '" + key + "' appears more than once; the runner allows an agent once per workflow.");
            }
            agents.add(key);
        }
        if (agents.isEmpty()) {
            warnings.add("The workflow has no catalog agents.");
        }
        return agents;
    }

    /** 1-based position of the gate's agent, or 0 when there is no gate or it cannot be placed. */
    private static int gatePosition(WorkflowDefinition definition, List<String> agents, List<String> warnings) {
        var gate = definition.approvalGate();
        if (gate == null || !gate.enabled()) {
            return 0;
        }
        int index = gate.placementStage() == null ? -1 : agents.indexOf(gate.placementStage());
        if (index < 0) {
            warnings.add("Approval gate stage '" + gate.placementStage() + "' is not among the workflow's agents; no approval node was added.");
            return 0;
        }
        return index + 1;
    }

    private Map<String, Object> inputNode(WorkflowDefinition definition) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("name", "prompt");
        field.put("type", "string");
        field.put("required", definition.promptRequired());
        return node("input", "input", "Prompt", Map.of("fields", List.of(field)));
    }

    private Map<String, Object> agentNode(String id, String agentRef, String prompt) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("agentRef", agentRef);
        config.put("prompt", prompt);
        config.put("tools", List.of());
        config.put("maxSteps", 10);
        return node(id, "agent", agentRef.substring(agentRef.lastIndexOf(':') + 1), config);
    }

    private Map<String, Object> approvalNode(String agentRef) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("prompt", "Review the result of " + agentRef.substring(agentRef.lastIndexOf(':') + 1) + ".");
        config.put("maxIterations", feedbackIterations);
        return node("approval", "approval", "Approval", config);
    }

    private Map<String, Object> outputNode(String value) {
        return node("output", "output", "Output", Map.of("value", value));
    }

    private static Map<String, Object> node(String id, String type, String label, Map<String, Object> config) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", id);
        node.put("type", type);
        node.put("label", label);
        node.put("config", config);
        return node;
    }

    private static Map<String, Object> edge(String source, String sourcePort, String target) {
        Map<String, Object> from = new LinkedHashMap<>();
        from.put("node", source);
        if (sourcePort != null) {
            from.put("port", sourcePort);
        }
        Map<String, Object> edge = new LinkedHashMap<>();
        edge.put("id", "e-" + source + "-" + target + (sourcePort == null ? "" : "-" + sourcePort));
        edge.put("source", from);
        edge.put("target", Map.of("node", target));
        return edge;
    }
}
