package nl.metafactory.agents.workflow;

import nl.metafactory.agents.config.WorkflowDefinitionProperties;
import nl.metafactory.agents.config.WorkflowTriggerProperties;
import nl.metafactory.agents.config.ApprovalGateProperties;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A workflow consists of references to catalog agents, stored in its graph only (ADR 002, P5). */
class WorkflowAgentLinkingTest {

    @TempDir
    Path root;

    WorkflowDefinitionRepository repository;

    static WorkflowDefinition workflow(String id, List<String> agents) {
        return new WorkflowDefinition(id, "Delivery", null, "wg-1", "desc", agents, List.of(), List.of(), List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null);
    }

    @BeforeEach
    void setUp() {
        var props = new WorkflowDefinitionProperties();
        props.setPath(root.toString());
        repository = new WorkflowDefinitionRepository(props, new YamlDefinitionStore(), new WorkflowGraphConverter(new ApprovalGateProperties()));
    }

    @Test
    void agentsAreStoredInTheGraphInOrderAndProjectedOnRead() throws Exception {
        var saved = repository.save(workflow("wf-1", List.of("a2a:litellm:business-analyst", "local:triage")));

        assertThat(saved.agentIds()).containsExactly("a2a:litellm:business-analyst", "local:triage");
        assertThat(repository.findById("wf-1").orElseThrow().agentIds())
                .containsExactly("a2a:litellm:business-analyst", "local:triage");
        assertThat(Files.readString(root.resolve("workflows/wf-1.yaml")))
                .contains("agentIds: []").contains("local:triage");
    }

    @Test
    void builtInStageIdsInAPreCatalogFileAreDroppedAndNotRewritten() throws Exception {
        Files.createDirectories(root.resolve("workflows"));
        Path file = root.resolve("workflows/wf-old.yaml");
        Files.writeString(file, "id: wf-old\nname: Old\ngroupId: wg-1\nagentIds:\n  - requirement\n  - realisation\nstatus: ACTIVE\n");
        byte[] before = Files.readAllBytes(file);

        assertThat(repository.findById("wf-old").orElseThrow().agentIds()).isEmpty();
        assertThat(Files.readAllBytes(file)).isEqualTo(before);
    }

    @Test
    void validatorAcceptsCatalogReferencesOnly() {
        var validator = new WorkflowDefinitionValidator(new WorkflowOrbValidator(null, null, new WorkflowTriggerProperties()),
                ref -> ref.agentId().equals("missing") ? Optional.of("Local agent 'missing' does not exist") : Optional.empty());

        validator.validateForWrite(workflow("wf-1", List.of("a2a:litellm:qa-engineer", "local:triage")));

        assertThatThrownBy(() -> validator.validateForWrite(workflow("wf-1", List.of("requirement"))))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("not an agent reference");
        assertThatThrownBy(() -> validator.validateForWrite(workflow("wf-1", List.of("local:missing"))))
                .hasMessageContaining("does not exist");
        assertThatThrownBy(() -> validator.validateForWrite(workflow("wf-1", List.of("local:triage", "local:triage"))))
                .hasMessageContaining("only once");
        // imports check syntax only (the catalog may not be reachable yet)
        validator.validateStructuralRulesForImport(workflow("wf-1", List.of("local:missing")));
    }
}
