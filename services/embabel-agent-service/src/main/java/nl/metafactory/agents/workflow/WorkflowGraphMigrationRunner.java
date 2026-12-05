package nl.metafactory.agents.workflow;

import nl.metafactory.agents.config.WorkflowDefinitionProperties;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import nl.metafactory.agents.workflow.model.WorkflowGraphConversionReport;
import nl.metafactory.agents.workflow.model.WorkflowGraphStatus;
import nl.metafactory.agents.workflow.model.WorkflowOrbMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.stream.Stream;

/**
 * Opt-in migration of every stored linear workflow to a graph (workflow-graph-backend-spec section 5).
 * Enabled with {@code openjcockpit.workflow-definitions.graph-migration=dry-run|apply}; off by default.
 * Uses {@link WorkflowGraphConverter}, the same code as the lazy path, so there is one conversion.
 *
 * <ul>
 *   <li>{@code dry-run} reads and converts in memory, writes nothing, and logs a report plus a usage
 *       summary (orbs, skills, subagents, MCP tools, PARALLEL orbs, repeated agents).</li>
 *   <li>{@code apply} first copies {@code workflows/} and the agent links to
 *       {@code workflows.bak-<timestamp>/} and aborts if that fails, then writes one workflow at a
 *       time; a workflow that fails is left untouched and reported.</li>
 * </ul>
 * With {@code --migration-only} the JVM exits afterwards: non-zero when any workflow is
 * {@code NEEDS_ATTENTION} or the migration failed, so a deploy step can gate on it. Run state
 * (parked runs) is never touched. Re-running changes nothing already converted.
 */
@Component
@Order(20)
public class WorkflowGraphMigrationRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(WorkflowGraphMigrationRunner.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private final WorkflowDefinitionProperties properties;
    private final WorkflowDefinitionRepository repository;
    private final WorkflowGraphConverter converter;
    private final IntConsumer exit;
    private final Clock clock;

    @Autowired
    public WorkflowGraphMigrationRunner(WorkflowDefinitionProperties properties, WorkflowDefinitionRepository repository,
                                        WorkflowGraphConverter converter) {
        this(properties, repository, converter, System::exit, Clock.systemUTC());
    }

    WorkflowGraphMigrationRunner(WorkflowDefinitionProperties properties, WorkflowDefinitionRepository repository,
                                 WorkflowGraphConverter converter, IntConsumer exit, Clock clock) {
        this.clock = clock;
        this.properties = properties;
        this.repository = repository;
        this.converter = converter;
        this.exit = exit;
    }

    public record Report(boolean apply, List<WorkflowGraphConversionReport> workflows, Map<String, Integer> usage,
                         Path backup) {
        public boolean needsAttention() {
            return workflows.stream().anyMatch(w -> w.graphStatus() == WorkflowGraphStatus.NEEDS_ATTENTION);
        }
    }

    @Override
    public void run(ApplicationArguments args) {
        String mode = properties.getGraphMigration() == null ? "off" : properties.getGraphMigration().trim().toLowerCase();
        if (mode.equals("off") || mode.isEmpty()) {
            return;
        }
        int code;
        try {
            if (!mode.equals("dry-run") && !mode.equals("apply")) {
                throw new IllegalArgumentException("graph-migration must be off, dry-run or apply, got '" + mode + "'");
            }
            Report report = migrate(mode.equals("apply"));
            log.info("Graph migration ({}) report: {}", mode, report);
            code = report.needsAttention() ? 1 : 0;
        } catch (RuntimeException e) {
            log.error("Graph migration failed; nothing further was written", e);
            code = 2;
        }
        if (args.containsOption("migration-only")) {
            exit.accept(code);
        }
    }

    public Report migrate(boolean apply) {
        List<WorkflowDefinition> definitions = repository.findAllWithoutConversion();
        Path backup = apply ? backup(definitions) : null;
        List<WorkflowGraphConversionReport> rows = new ArrayList<>();
        for (WorkflowDefinition definition : definitions) {
            rows.add(convertOne(definition, apply));
        }
        return new Report(apply, List.copyOf(rows), usage(definitions), backup);
    }

    private WorkflowGraphConversionReport convertOne(WorkflowDefinition definition, boolean apply) {
        if (WorkflowGraphConverter.hasGraph(definition)) {
            return new WorkflowGraphConversionReport(definition.id(), "ALREADY_CONVERTED", definition.graphStatus(), List.of());
        }
        try {
            var result = converter.fromLinear(definition);
            if (apply) {
                repository.save(definition.withGraph(result.graph(), result.status()));
            }
            return new WorkflowGraphConversionReport(definition.id(), apply ? "CONVERTED" : "WOULD_CONVERT",
                    result.status(), result.warnings());
        } catch (RuntimeException e) {
            return new WorkflowGraphConversionReport(definition.id(), "FAILED", WorkflowGraphStatus.NEEDS_ATTENTION,
                    List.of("Left untouched: " + e.getMessage()));
        }
    }

    private Path backup(List<WorkflowDefinition> definitions) {
        Path source = repository.definitionsDirectory();
        Path target = source.resolveSibling(source.getFileName() + ".bak-" + STAMP.format(Instant.now(clock)));
        try {
            Files.createDirectories(target);
            if (Files.isDirectory(source)) {
                try (Stream<Path> files = Files.walk(source)) {
                    for (Path file : (Iterable<Path>) files::iterator) {
                        Path copy = target.resolve(source.relativize(file).toString());
                        if (Files.isDirectory(file)) {
                            Files.createDirectories(copy);
                        } else {
                            Files.copy(file, copy);
                        }
                    }
                }
            }
            Map<String, List<String>> links = new LinkedHashMap<>();
            definitions.forEach(d -> links.put(d.id(), d.agentIds() == null ? List.of() : d.agentIds()));
            Files.writeString(target.resolve("workflow_agent_refs.json"),
                    JsonMapper.builder().build().writerWithDefaultPrettyPrinter().writeValueAsString(links));
            return target;
        } catch (IOException e) {
            throw new UncheckedIOException("Backup failed, migration aborted: " + target, e);
        }
    }

    private static Map<String, Integer> usage(List<WorkflowDefinition> definitions) {
        Map<String, Integer> usage = new LinkedHashMap<>();
        usage.put("workflows", definitions.size());
        usage.put("withOrbs", count(definitions, d -> d.workflowOrbs() != null && !d.workflowOrbs().isEmpty()));
        usage.put("withParallelOrbs", count(definitions, d -> d.workflowOrbs() != null
                && d.workflowOrbs().stream().anyMatch(o -> o.mode() == WorkflowOrbMode.PARALLEL)));
        usage.put("withSkills", count(definitions, d -> d.skillNames() != null && !d.skillNames().isEmpty()));
        usage.put("withSubagents", count(definitions, d -> d.subagentNames() != null && !d.subagentNames().isEmpty()));
        usage.put("withMcpTools", count(definitions, d -> d.mcpTools() != null && !d.mcpTools().isEmpty()));
        usage.put("withRepeatedAgents", count(definitions, d -> d.agentIds() != null
                && d.agentIds().stream().distinct().count() != d.agentIds().size()));
        return usage;
    }

    private static int count(List<WorkflowDefinition> definitions, java.util.function.Predicate<WorkflowDefinition> test) {
        return (int) definitions.stream().filter(test).count();
    }
}
