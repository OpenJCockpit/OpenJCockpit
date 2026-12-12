package nl.metafactory.agents.workflow;

import nl.metafactory.agents.config.ApprovalGateProperties;
import nl.metafactory.agents.approval.model.ApprovalGateConfig;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkflowGraphValidatorTest {

    private final WorkflowGraphValidator validator = validator(ref -> Optional.empty());

    private static WorkflowGraphValidator validator(nl.metafactory.agents.workflow.agents.AgentReferenceCheck check) {
        try {
            return new WorkflowGraphValidator(check);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
    private final WorkflowGraphConverter converter = new WorkflowGraphConverter(new ApprovalGateProperties());
    private final JsonMapper mapper = JsonMapper.builder().build();

    private Map<String, Object> converted(List<String> agents, ApprovalGateConfig gate) {
        return converter.fromLinear(new WorkflowDefinition("wf-1", "Flow", null, "wg-1", null, agents, List.of(), List.of(),
                List.of(), null, null, true, null, "ACTIVE", null, null, gate, null)).graph();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> read(String json) {
        return mapper.readValue(json, Map.class);
    }

    @Test
    void convertedGraphsAreValid() {
        assertThat(validator.problems(converted(List.of("local:a"), null))).isEmpty();
        assertThat(validator.problems(converted(List.of("local:a", "local:b", "local:c"), new ApprovalGateConfig(true, "local:b")))).isEmpty();
        assertThat(validator.problems(converted(List.of("a2a:litellm:qa-engineer"), new ApprovalGateConfig(true, "a2a:litellm:qa-engineer")))).isEmpty();
    }

    @Test
    void everySharedDesignerExampleSatisfiesTheSchema() throws IOException {
        Path dir = Path.of("src/test/resources/workflow-graph/examples");
        List<String> failures = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : (Iterable<Path>) files.sorted()::iterator) {
                List<String> problems = validator.schemaProblems(read(Files.readString(file)));
                if (!problems.isEmpty()) {
                    failures.add(file.getFileName() + ": " + problems);
                }
            }
        }
        assertThat(failures).isEmpty();
    }

    @Test
    void emptyAndSchemaViolationsAreReported() {
        assertThat(validator.problems(null)).containsExactly("The graph document is empty.");
        assertThat(validator.problems(Map.of())).containsExactly("The graph document is empty.");
        assertThat(validator.problems(Map.of("schemaVersion", 2))).isNotEmpty();
    }

    @Test
    void structuralProblemsAreReported() {
        var graph = read("""
                {"schemaVersion":2,"id":"wf","name":"n","nodes":[
                  {"id":"input","type":"input","config":{"fields":[]}},
                  {"id":"input","type":"input","config":{"fields":[]}},
                  {"id":"a","type":"agent","config":{"agentRef":"nope","prompt":"{{ghost.text}} {{$vars.x}} {{input.prompt}}","tools":[],"maxSteps":3}},
                  {"id":"island","type":"output","config":{"value":""}}],
                 "edges":[{"id":"e1","source":{"node":"input"},"target":{"node":"a"}},
                          {"id":"e2","source":{"node":"a"},"target":{"node":"missing"}}]}""");

        assertThat(validator.problems(graph)).anyMatch(p -> p.contains("Duplicate node id 'input'"))
                .anyMatch(p -> p.contains("unknown target node 'missing'"))
                .anyMatch(p -> p.contains("catalog agent reference"))
                .anyMatch(p -> p.contains("'island' is not reachable"))
                .anyMatch(p -> p.contains("unknown node 'ghost'"))
                .noneMatch(p -> p.contains("$vars") || p.contains("'input.prompt'"));
    }

    @Test
    void graphWithoutAgentNodeAndMissingCatalogAgentAreReported() {
        var noAgent = read("""
                {"schemaVersion":2,"id":"wf","name":"n","nodes":[{"id":"input","type":"input","config":{"fields":[]}}],"edges":[]}""");
        var strict = validator(ref -> Optional.of("Agent " + ref.key() + " does not exist"));

        assertThat(validator.problems(noAgent)).contains("A workflow needs at least one agent node.");
        assertThat(strict.problems(converted(List.of("local:a"), null))).anyMatch(p -> p.contains("does not exist"));
    }

    @Test
    void aMissingSchemaResourceFailsFast() {
        assertThatThrownBy(() -> new WorkflowGraphValidator(ref -> Optional.empty(), "workflow-graph/nope.json"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("nope.json");
    }

    @Test
    void requireValidThrowsBadRequestWithProblems() {
        assertThatThrownBy(() -> validator.requireValid(Map.of()))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Invalid workflow graph");
        validator.requireValid(converted(List.of("local:a"), null));
    }

    // ---- graph execution v1 rule set -----------------------------------------------------------------------

    @Test
    void executableProblemsRejectNodeTypesTheRunnerCannotRunAndBadConditions() {
        Map<String, Object> graph = read("""
                {"nodes":[
                  {"id":"input","type":"input","config":{"fields":[]}},
                  {"id":"x","type":"llm","config":{}},
                  {"id":"gate","type":"condition","config":{"branches":[
                    {"id":"a","when":"nothing"},{"id":"else","else":true}]}},
                  {"id":"gate2","type":"condition","config":{"branches":[{"id":"ok","when":"1 == 1"}]}}],
                 "edges":[]}""");

        assertThat(WorkflowGraphValidator.executableProblems(graph)).containsExactly(
                "Node 'x' has type 'llm', which the runner cannot execute yet.",
                "Condition 'gate' branch 'a': when must contain a comparison operator.");
    }

    @Test
    void executableProblemsNeedExactlyOneInputNode() {
        assertThat(WorkflowGraphValidator.executableProblems(read("{\"nodes\":[],\"edges\":[]}")))
                .containsExactly("A workflow needs exactly one input node, found 0.");
        assertThat(WorkflowGraphValidator.executableProblems(read(
                "{\"nodes\":[{\"id\":\"i\",\"type\":\"input\",\"config\":{}},{\"id\":\"j\",\"type\":\"input\",\"config\":{}}],\"edges\":[]}")))
                .containsExactly("A workflow needs exactly one input node, found 2.");
        assertThat(WorkflowGraphValidator.executableProblems(read(
                "{\"nodes\":[{\"id\":\"i\",\"type\":\"input\",\"config\":{}},{\"id\":\"a\",\"type\":\"agent\",\"config\":{}},"
                        + "{\"id\":\"o\",\"type\":\"output\",\"config\":{}},{\"id\":\"p\",\"type\":\"approval\",\"config\":{}}],\"edges\":[]}")))
                .isEmpty();
    }
}
