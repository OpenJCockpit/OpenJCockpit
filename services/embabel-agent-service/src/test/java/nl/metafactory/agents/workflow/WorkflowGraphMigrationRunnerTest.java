package nl.metafactory.agents.workflow;

import nl.metafactory.agents.config.ApprovalGateProperties;
import nl.metafactory.agents.config.WorkflowDefinitionProperties;
import nl.metafactory.agents.workflow.agents.InMemoryWorkflowAgentLinks;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import nl.metafactory.agents.workflow.model.WorkflowGraphStatus;
import nl.metafactory.agents.workflow.model.WorkflowOrb;
import nl.metafactory.agents.workflow.model.WorkflowOrbMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkflowGraphMigrationRunnerTest {

    private WorkflowDefinitionProperties properties;
    private WorkflowDefinitionRepository plain;
    private WorkflowGraphConverter converter;
    private final List<Integer> exits = new ArrayList<>();
    private Path root;

    @BeforeEach
    void setUp(@TempDir Path tempDir) {
        root = tempDir;
        properties = new WorkflowDefinitionProperties();
        properties.setPath(tempDir.toString());
        converter = new WorkflowGraphConverter(new ApprovalGateProperties());
        // Without a converter the repository never converts on read, which is how a pre-graph store looks.
        plain = new WorkflowDefinitionRepository(properties, new YamlDefinitionStore(), new InMemoryWorkflowAgentLinks());
    }

    private WorkflowGraphMigrationRunner runner() {
        return new WorkflowGraphMigrationRunner(properties, plain, converter, exits::add, java.time.Clock.systemUTC());
    }

    private void save(String id, List<String> agents, List<WorkflowOrb> orbs) {
        plain.save(new WorkflowDefinition(id, id, null, "wg-1", null, agents, List.of(), List.of("skill"), List.of(), null, null,
                false, null, "ACTIVE", null, null, null, orbs));
    }

    @Test
    void dryRunWritesNothingAndReportsUsage() {
        save("wf-1", List.of("local:a"), List.of());
        save("wf-2", List.of("local:a", "local:a"), List.of(new WorkflowOrb("wf-1", WorkflowOrbMode.PARALLEL, null)));

        var report = runner().migrate(false);

        assertThat(report.workflows()).extracting("outcome").containsOnly("WOULD_CONVERT");
        assertThat(report.needsAttention()).isTrue();
        assertThat(report.usage()).containsEntry("workflows", 2).containsEntry("withOrbs", 1)
                .containsEntry("withParallelOrbs", 1).containsEntry("withSkills", 2).containsEntry("withRepeatedAgents", 1);
        assertThat(report.backup()).isNull();
        assertThat(plain.findAllWithoutConversion()).allMatch(w -> w.graph() == null);
    }

    @Test
    void applyBacksUpConvertsAndIsIdempotent() throws IOException {
        save("wf-1", List.of("local:a"), List.of());

        var first = runner().migrate(true);
        var later = java.time.Clock.fixed(java.time.Instant.now().plusSeconds(60), java.time.ZoneOffset.UTC);
        var second = new WorkflowGraphMigrationRunner(properties, plain, converter, exits::add, later).migrate(true);

        assertThat(first.workflows()).extracting("outcome").containsExactly("CONVERTED");
        assertThat(first.needsAttention()).isFalse();
        assertThat(first.backup()).isDirectory();
        assertThat(first.backup().resolve("workflow_agent_refs.json")).content().contains("local:a");
        try (Stream<Path> files = Files.walk(first.backup())) {
            assertThat(files.map(Path::toString)).anyMatch(p -> p.endsWith("wf-1.yaml") || p.endsWith("wf-1.yml"));
        }
        var stored = plain.findAllWithoutConversion().getFirst();
        assertThat(stored.graphStatus()).isEqualTo(WorkflowGraphStatus.CONVERTED);
        assertThat(stored.agentIds()).containsExactly("local:a");
        assertThat(second.workflows()).extracting("outcome").containsExactly("ALREADY_CONVERTED");
    }

    @Test
    void runnerIsOffByDefaultAndExitsOnlyWithMigrationOnly() {
        save("wf-1", List.of("local:a"), List.of());

        runner().run(new DefaultApplicationArguments("--migration-only"));
        assertThat(exits).isEmpty();
        assertThat(plain.findAllWithoutConversion()).allMatch(w -> w.graph() == null);

        properties.setGraphMigration("dry-run");
        runner().run(new DefaultApplicationArguments());
        assertThat(exits).isEmpty();
        runner().run(new DefaultApplicationArguments("--migration-only"));
        assertThat(exits).containsExactly(0);
    }

    @Test
    void exitCodeIsOneWhenAWorkflowNeedsAttentionAndTwoOnBadModeOrFailure() {
        save("wf-1", List.of(), List.of());
        properties.setGraphMigration("apply");
        runner().run(new DefaultApplicationArguments("--migration-only"));

        properties.setGraphMigration("bogus");
        runner().run(new DefaultApplicationArguments("--migration-only"));

        assertThat(exits).containsExactly(1, 2);
    }

    @Test
    void aFailingConversionIsReportedAndTheRunContinues() {
        save("wf-1", List.of("local:a"), List.of());
        save("wf-2", List.of("local:b"), List.of());
        var failing = new WorkflowGraphConverter(new ApprovalGateProperties()) {
            @Override
            public ConversionResult fromLinear(WorkflowDefinition definition) {
                if (definition.id().equals("wf-1")) {
                    throw new IllegalStateException("boom");
                }
                return super.fromLinear(definition);
            }
        };

        var report = new WorkflowGraphMigrationRunner(properties, plain, failing, exits::add, java.time.Clock.systemUTC()).migrate(true);

        assertThat(report.workflows()).extracting("outcome").containsExactlyInAnyOrder("FAILED", "CONVERTED");
        assertThat(report.needsAttention()).isTrue();
    }

    @Test
    void backupFailureAbortsBeforeAnyWrite() throws IOException {
        save("wf-1", List.of("local:a"), List.of());
        var clock = java.time.Clock.fixed(java.time.Instant.parse("2026-12-05T10:00:00Z"), java.time.ZoneOffset.UTC);
        // A file where the backup folder must go makes the backup fail.
        Files.writeString(root.resolve("workflows.bak-20261205T100000Z"), "in the way");
        var runner = new WorkflowGraphMigrationRunner(properties, plain, converter, exits::add, clock);

        assertThatThrownBy(() -> runner.migrate(true)).hasMessageContaining("Backup failed");
        assertThat(plain.findAllWithoutConversion()).allMatch(w -> w.graph() == null);
    }
}
