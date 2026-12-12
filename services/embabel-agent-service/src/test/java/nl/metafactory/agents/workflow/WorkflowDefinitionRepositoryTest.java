package nl.metafactory.agents.workflow;

import nl.metafactory.agents.approval.model.ApprovalGateConfig;
import nl.metafactory.agents.config.WorkflowDefinitionProperties;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class WorkflowDefinitionRepositoryTest {

    private YamlDefinitionStore store;
    private Path workflowsDir;
    private WorkflowDefinitionRepository repository;

    @BeforeEach
    void setUp(@TempDir Path tempDir) {
        var properties = new WorkflowDefinitionProperties();
        properties.setPath(tempDir.toString());
        store = new YamlDefinitionStore();
        workflowsDir = tempDir.resolve("workflows");
        repository = new WorkflowDefinitionRepository(properties, store, new nl.metafactory.agents.workflow.WorkflowGraphConverter(new nl.metafactory.agents.config.ApprovalGateProperties()));
    }

    @Test
    void findAllReturnsEmptyWhenNoneSaved() {
        assertThat(repository.findAll()).isEmpty();
    }

    @Test
    void saveThenFindByIdRoundTrips() {
        var workflow = new WorkflowDefinition("wf-1", "Onboarding", "Noordzee Logistics", null, "desc",
                java.util.List.of("local:requirement"), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null);

        repository.save(workflow);

        assertThat(repository.findById("wf-1")).get().usingRecursiveComparison()
                .ignoringFields("graph", "graphStatus").isEqualTo(workflow);
    }

    private static WorkflowDefinition withOrb(String id) {
        var orb = new nl.metafactory.agents.workflow.model.WorkflowOrb("wf-child",
                nl.metafactory.agents.workflow.model.WorkflowOrbMode.SEQUENTIAL, "local:b", null);
        return new WorkflowDefinition(id, "Chain", "Project", null, "desc",
                java.util.List.of("local:a", "local:b"), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, java.util.List.of(orb), null, null);
    }

    @Test
    void savingALinearWorkflowAnchorsItsOrbsToGraphNodes() {
        var saved = repository.save(withOrb("wf-orb"));

        assertThat(saved.workflowOrbs()).singleElement().satisfies(orb -> {
            assertThat(orb.placementStage()).isEqualTo("local:b");
            assertThat(orb.placementNodeId()).isEqualTo("agent_2");
        });
        assertThat(repository.findById("wf-orb").orElseThrow().workflowOrbs().get(0).placementNodeId()).isEqualTo("agent_2");
    }

    @Test
    void readingAGraphlessFileAnchorsItsOrbsWithoutWritingIt() throws Exception {
        Files.createDirectories(workflowsDir);
        store.save(workflowsDir, "wf-old", withOrb("wf-old"));
        var stored = store.find(workflowsDir, "wf-old", WorkflowDefinition.class).orElseThrow();
        assertThat(stored.graph()).isNull();

        var read = repository.findById("wf-old").orElseThrow();

        assertThat(read.workflowOrbs().get(0).placementNodeId()).isEqualTo("agent_2");
        assertThat(store.find(workflowsDir, "wf-old", WorkflowDefinition.class).orElseThrow().graph()).isNull();
    }

    @Test
    void findByIdReturnsEmptyWhenMissing() {
        assertThat(repository.findById("missing")).isEmpty();
    }

    @Test
    void deleteByIdRemovesTheDefinition() {
        var workflow = new WorkflowDefinition("wf-2", "Name", "Project", null, "desc",
                java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null);
        repository.save(workflow);

        assertThat(repository.deleteById("wf-2")).isTrue();
        assertThat(repository.findById("wf-2")).isEmpty();
    }

    @Test
    void saveGeneratesIdWhenBlank() {
        var workflow = new WorkflowDefinition("", "No id yet", "Project", null, "desc",
                java.util.List.of("local:requirement"), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null);

        var saved = repository.save(workflow);

        assertThat(saved.id()).isNotBlank();
        assertThat(repository.findById(saved.id())).contains(saved);
    }

    @Test
    void saveGeneratesIdWhenNull() {
        var workflow = new WorkflowDefinition(null, "No id yet", "Project", null, "desc",
                java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null);

        var saved = repository.save(workflow);

        assertThat(saved.id()).isNotBlank();
        assertThat(repository.findById(saved.id())).contains(saved);
    }

    @Test
    void findAllGeneratesIdForLegacyRecordMissingIdAndRemovesTheOldFile() {
        var legacy = new WorkflowDefinition("", "Legacy workflow", "Project", null, "desc",
                java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null);
        store.save(workflowsDir, "", legacy);

        var all = repository.findAll();

        assertThat(all).hasSize(1);
        var repaired = all.get(0);
        assertThat(repaired.id()).isNotBlank();
        assertThat(repaired.name()).isEqualTo("Legacy workflow");
        assertThat(store.find(workflowsDir, "", WorkflowDefinition.class)).isEmpty();
        assertThat(repository.findById(repaired.id())).contains(repaired);
    }

    @Test
    void findByIdGeneratesIdForLegacyRecordMissingIdAndRemovesTheOldFile() {
        var legacy = new WorkflowDefinition(null, "Legacy workflow", "Project", null, "desc",
                java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null);
        store.save(workflowsDir, "legacy", legacy);

        var found = repository.findById("legacy");

        assertThat(found).isPresent();
        assertThat(found.get().id()).isNotBlank();
        assertThat(store.find(workflowsDir, "legacy", WorkflowDefinition.class)).isEmpty();
        assertThat(repository.findById(found.get().id())).contains(found.get());
    }

    // ── Gate configuration survival (AC-05/AC-06/BR-34) ─────────────────────────

    @Test
    void saveThenFindByIdRoundTripsAGateConfiguration() {
        var workflow = new WorkflowDefinition("wf-gate", "Onboarding", "Noordzee Logistics", null, "desc",
                java.util.List.of("local:requirement", "local:realisation"), java.util.List.of(), java.util.List.of(),
                java.util.List.of(), null, null, false, null, "ACTIVE", null, null,
                new ApprovalGateConfig(true, "local:realisation"), null);

        repository.save(workflow);

        var found = repository.findById("wf-gate");
        assertThat(found).get().usingRecursiveComparison().ignoringFields("graph", "graphStatus").isEqualTo(workflow);
        assertThat(found.get().approvalGate().enabled()).isTrue();
        assertThat(found.get().approvalGate().placementStage()).isEqualTo("local:realisation");
    }

    @Test
    void loadingAPreFeatureYamlFileWithNoApprovalGateKeySucceedsAndReadsAsDisabled() throws Exception {
        // AC-05/BR-34: a workflow YAML written before this feature has no `approvalGate` key at
        // all. Batch B1's tolerant deserialization plus this field being nullable means it must
        // load successfully with the gate treated as disabled (null, not an exception).
        var fixture = Path.of("src/test/resources/workflows/pre-feature-workflow.yaml");
        Files.createDirectories(workflowsDir);
        Files.copy(fixture, workflowsDir.resolve("pre-feature-workflow.yaml"));

        var found = repository.findById("pre-feature-workflow");

        assertThat(found).isPresent();
        assertThat(found.get().approvalGate()).isNull();
        assertThat(repository.findAll()).extracting(WorkflowDefinition::id).contains("pre-feature-workflow");
    }

    @Test
    void findAllSkipsAMalformedDefinitionFileAndReturnsTheRemainingValidOnes() throws java.io.IOException {
        var wf1 = new WorkflowDefinition("wf-1", "Onboarding", "Noordzee Logistics", null, "desc",
                java.util.List.of("local:requirement"), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null);
        var wf2 = new WorkflowDefinition("wf-2", "Offboarding", "Noordzee Logistics", null, "desc",
                java.util.List.of("local:requirement"), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null);
        repository.save(wf1);
        repository.save(wf2);
        Files.createDirectories(workflowsDir);
        Files.writeString(workflowsDir.resolve("zz-broken.yaml"), "- not\n- an\n- object\n");

        assertThat(repository.findAll()).hasSize(2);
    }

    // ── D-4: persist(...) choke point strips lastExecutionStatus/lastExecutionAt ──

    @Test
    void saveStripsLastExecutionStatusAndLastExecutionAtFromTheOnDiskFile() throws Exception {
        var workflow = new WorkflowDefinition("wf-strip-1", "Onboarding", "Noordzee Logistics", null, "desc",
                java.util.List.of("local:requirement"), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", "RUNNING", java.time.Instant.now(), null, null);

        repository.save(workflow);

        var rawContent = Files.readString(workflowsDir.resolve("wf-strip-1.yaml"));
        assertThat(rawContent).doesNotContain("RUNNING");

        var reloaded = repository.findById("wf-strip-1").orElseThrow();
        assertThat(reloaded.lastExecutionStatus()).isNull();
        assertThat(reloaded.lastExecutionAt()).isNull();
    }

    @Test
    void ensureIdRepairPathAlsoStripsLastExecutionFields() throws Exception {
        var legacy = new WorkflowDefinition("", "Legacy with status", "Project", null, "desc",
                java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", "CANCELLED", java.time.Instant.now(), null, null);
        store.save(workflowsDir, "some-temp-key", legacy);

        var all = repository.findAll();

        assertThat(all).hasSize(1);
        var repaired = all.get(0);
        assertThat(repaired.lastExecutionStatus()).isNull();
        assertThat(repaired.lastExecutionAt()).isNull();

        var rawContent = Files.readString(workflowsDir.resolve(repaired.id() + ".yaml"));
        assertThat(rawContent).doesNotContain("CANCELLED");
    }

    @Test
    void preGraphYamlGainsAGraphWhenResaved() throws Exception {
        Files.createDirectories(workflowsDir);
        var workflow = new WorkflowDefinition("wf-legacy", "Legacy", "Project", null, "desc",
                java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null);
        store.save(workflowsDir, "wf-legacy", workflow);
        Path file = workflowsDir.resolve("wf-legacy.yaml");
        assertThat(Files.readString(file)).doesNotContain("graph");

        repository.save(repository.findById("wf-legacy").orElseThrow());

        // The graph is the only copy of a workflow's topology, so every save writes one (an empty starter graph here).
        assertThat(Files.readString(file)).contains("graph:").contains("NEEDS_ATTENTION");
    }

    @Test
    void graphAndStatusRoundTripThroughYaml() {
        var graph = java.util.Map.<String, Object>of("schemaVersion", 2,
                "nodes", java.util.List.of(java.util.Map.of("id", "input", "type", "input")));
        var workflow = new WorkflowDefinition("wf-g", "Graph", "Project", null, "desc",
                java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null)
                .withGraph(graph, nl.metafactory.agents.workflow.model.WorkflowGraphStatus.CONVERTED);

        repository.save(workflow);

        var loaded = repository.findById("wf-g").orElseThrow();
        assertThat(loaded.graph()).isEqualTo(graph);
        assertThat(loaded.graphStatus()).isEqualTo(nl.metafactory.agents.workflow.model.WorkflowGraphStatus.CONVERTED);
    }

    @Test
    void aGraphlessFileIsConvertedInMemoryOnReadAndTheGraphIsPersistedOnSave() throws java.io.IOException {
        java.nio.file.Files.createDirectories(workflowsDir);
        java.nio.file.Files.writeString(workflowsDir.resolve("wf-1.yaml"),
                "id: wf-1\nname: Onboarding\ngroupId: wg-1\nagentIds:\n  - local:a\nstatus: ACTIVE\n");
        byte[] before = java.nio.file.Files.readAllBytes(workflowsDir.resolve("wf-1.yaml"));

        // A read hands out a graph and the agents projected from it, but writes nothing.
        assertThat(repository.findById("wf-1")).get().satisfies(w -> {
            assertThat(w.graph()).containsKey("nodes");
            assertThat(w.graphStatus()).isEqualTo(nl.metafactory.agents.workflow.model.WorkflowGraphStatus.CONVERTED);
            assertThat(w.agentIds()).containsExactly("local:a");
        });
        assertThat(repository.findAll()).allMatch(w -> w.graph() != null);
        assertThat(java.nio.file.Files.readAllBytes(workflowsDir.resolve("wf-1.yaml"))).isEqualTo(before);

        // A save persists the graph and drops the stored topology: the graph is the only copy.
        repository.save(repository.findById("wf-1").orElseThrow().withId("wf-2"));
        String stored = java.nio.file.Files.readString(workflowsDir.resolve("wf-2.yaml"));
        assertThat(stored).contains("graph:").contains("local:a").contains("agentIds: []");
        assertThat(repository.findById("wf-2")).get().satisfies(w -> assertThat(w.agentIds()).containsExactly("local:a"));
    }

    private WorkflowDefinitionProperties properties() {
        var properties = new WorkflowDefinitionProperties();
        properties.setPath(workflowsDir.getParent().toString());
        return properties;
    }

    private WorkflowDefinitionRepository withLegacyLinks(java.util.Map<String, java.util.List<String>> rows) {
        var properties = new WorkflowDefinitionProperties();
        properties.setPath(workflowsDir.getParent().toString());
        var legacy = org.mockito.Mockito.mock(LegacyAgentLinks.class);
        org.mockito.Mockito.when(legacy.find(org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(call -> rows.getOrDefault(call.<String>getArgument(0), java.util.List.of()));
        return new WorkflowDefinitionRepository(properties, store,
                new WorkflowGraphConverter(new nl.metafactory.agents.config.ApprovalGateProperties()), legacy);
    }

    private WorkflowDefinition preGraphFile(String id) {
        return new WorkflowDefinition(id, "Legacy", "Project", null, "desc",
                java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null);
    }

    @Test
    void aFileFromBeforeTheGraphKeepsTheAgentsItWasLinkedWith() {
        store.save(workflowsDir, "wf-old", preGraphFile("wf-old"));
        var repo = withLegacyLinks(java.util.Map.of("wf-old", java.util.List.of("local:analyst", "local:developer")));

        var found = repo.findById("wf-old").orElseThrow();

        assertThat(found.agentIds()).containsExactly("local:analyst", "local:developer");
        assertThat(found.graphStatus()).isEqualTo(nl.metafactory.agents.workflow.model.WorkflowGraphStatus.CONVERTED);
        assertThat(repo.findAll()).singleElement().extracting(WorkflowDefinition::agentIds)
                .isEqualTo(java.util.List.of("local:analyst", "local:developer"));
    }

    @Test
    void aFileWithoutAnIdIsRepairedWithTheAgentsLinkedToItsStoredKey() {
        store.save(workflowsDir, "old-key", preGraphFile(null));
        var repo = withLegacyLinks(java.util.Map.of("old-key", java.util.List.of("local:analyst")));

        var found = repo.findAll();

        assertThat(found).singleElement().extracting(WorkflowDefinition::agentIds)
                .isEqualTo(java.util.List.of("local:analyst"));
    }

    @Test
    void aFileThatAlreadyHasAGraphOrAgentsIgnoresTheLegacyTable() {
        var rows = java.util.Map.of("wf-new", java.util.List.of("local:stale"), "wf-lin", java.util.List.of("local:stale"));
        var repo = withLegacyLinks(rows);
        repo.save(new WorkflowDefinition("wf-new", "New", "Project", null, "desc",
                java.util.List.of("local:analyst"), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null));
        store.save(workflowsDir, "wf-lin", new WorkflowDefinition("wf-lin", "Lin", "Project", null, "desc",
                java.util.List.of("local:analyst"), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                null, null, false, null, "ACTIVE", null, null, null, null));

        assertThat(repo.findById("wf-new").orElseThrow().agentIds()).containsExactly("local:analyst");
        assertThat(repo.findById("wf-lin").orElseThrow().agentIds()).containsExactly("local:analyst");
    }
}
