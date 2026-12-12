package nl.metafactory.agents.workflow;

import nl.metafactory.agents.config.WorkflowDefinitionProperties;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

@Component
public class WorkflowDefinitionRepository {

    private final Path dir;
    private final YamlDefinitionStore store;
    private final WorkflowGraphConverter graphConverter;
    private final Function<String, List<String>> legacyAgents;

    @Autowired
    public WorkflowDefinitionRepository(WorkflowDefinitionProperties properties, YamlDefinitionStore store,
                                        WorkflowGraphConverter graphConverter, LegacyAgentLinks legacyLinks) {
        this(properties, store, graphConverter, legacyLinks::find);
    }

    /** For a store without a retired linking table: no workflow has a legacy agent order. */
    public WorkflowDefinitionRepository(WorkflowDefinitionProperties properties, YamlDefinitionStore store,
                                        WorkflowGraphConverter graphConverter) {
        this(properties, store, graphConverter, id -> List.of());
    }

    private WorkflowDefinitionRepository(WorkflowDefinitionProperties properties, YamlDefinitionStore store,
                                         WorkflowGraphConverter graphConverter,
                                         Function<String, List<String>> legacyAgents) {
        this.dir = Path.of(properties.getPath(), "workflows");
        this.store = store;
        this.graphConverter = graphConverter;
        this.legacyAgents = legacyAgents;
    }

    public List<WorkflowDefinition> findAll() {
        return store.listWithKeys(dir, WorkflowDefinition.class).stream()
                .map(entry -> withDerivedTopology(withGraph(entry.getKey(), ensureId(entry.getKey(), entry.getValue()))))
                .toList();
    }

    public Optional<WorkflowDefinition> findById(String id) {
        return store.find(dir, id, WorkflowDefinition.class)
                .map(definition -> withDerivedTopology(withGraph(id, ensureId(id, definition))));
    }

    /**
     * Lazy conversion (backend spec section 5, step 1), deliberately in memory only: a reader never
     * sees a workflow without a graph, but a read never writes. Persisting here would rewrite every
     * file at the first boot, before the migration's dry-run and backup, and would make the "point of
     * no return" implicit. The graph reaches disk on the next write ({@link #save}) or the migration.
     * A failed conversion only sets {@code NEEDS_ATTENTION}; it never blocks a read.
     */
    private WorkflowDefinition withGraph(String storedKey, WorkflowDefinition definition) {
        return anchored(graphConverter.convert(withLegacyAgents(storedKey, definition)));
    }

    /**
     * Orbs of a workflow that was just converted from its linear form anchor to graph nodes, so the interpreter
     * (which reads {@code placementNodeId}) does not skip them. Idempotent; an ambiguous anchor stays as it is.
     */
    private static WorkflowDefinition anchored(WorkflowDefinition definition) {
        return WorkflowOrbAnchors.reanchor(definition).definition();
    }

    /**
     * A file from the release before the graph holds neither a graph nor agents (the agent order was in
     * the linking table, V4); V8 keeps that table as {@code workflow_agent_refs_legacy}. Without this a
     * graph-less file would convert to an empty workflow and silently lose its agents.
     */
    private WorkflowDefinition withLegacyAgents(String storedKey, WorkflowDefinition definition) {
        boolean hasAgents = definition.agentIds() != null && !definition.agentIds().isEmpty();
        if (hasAgents || WorkflowGraphConverter.hasGraph(definition)) {
            return definition;
        }
        return definition.withAgentIds(legacyAgents.apply(hasId(definition) ? definition.id() : storedKey));
    }

    /**
     * {@code agentIds} and {@code approvalGate} are no longer stored (ADR 002, P5): the graph is the only
     * source of a workflow's topology. They stay on the object as a read-only projection of a graph the run
     * loop can execute, so the API, the spec queue and the run state keep working; a graph that is not a
     * chain projects to no agents.
     */
    private WorkflowDefinition withDerivedTopology(WorkflowDefinition definition) {
        // Always called after the converter, which gives every definition at least an input node.
        var plan = WorkflowGraphRunPlanner.plan(definition.graph());
        return plan.executable()
                ? definition.withTopology(plan.agentIds(), plan.approvalGate())
                : definition.withTopology(List.of(), null);
    }

    public WorkflowDefinition save(WorkflowDefinition definition) {
        WorkflowDefinition withId = hasId(definition) ? definition : withGeneratedId(definition);
        // New and imported workflows (and the seed bundle) get their graph here, so a fresh install
        // never holds linear-only workflows (spec section 5, steps 3 and 4).
        return withDerivedTopology(persist(anchored(graphConverter.convert(withId))));
    }

    public boolean deleteById(String id) {
        return store.delete(dir, id);
    }

    /**
     * Repairs a definition that was persisted without an id (or whose id no longer matches
     * the file it was loaded from): without an id it can never be addressed again via the
     * {id}-based API routes, so on every load we generate one and re-save it under that id,
     * removing the now-superseded file.
     */
    private WorkflowDefinition ensureId(String storedKey, WorkflowDefinition definition) {
        if (hasId(definition)) {
            return definition;
        }
        // Legacy agents are looked up under the stored key, before the new id exists. Converted first: this
        // rewrite would otherwise strip the topology a graph-less file still carries.
        WorkflowDefinition withId = withGeneratedId(withLegacyAgents(storedKey, definition));
        WorkflowDefinition saved = persist(anchored(graphConverter.convert(withId)));
        if (!withId.id().equals(storedKey)) {
            store.delete(dir, storedKey);
        }
        return saved;
    }

    /**
     * BR-5/BR-2 (workflow-execution-state-to-database): the definition file is configuration
     * only. lastExecutionStatus/lastExecutionAt are runtime state owned by agent_runs and are
     * stripped here — the single point through which every definition write passes — so no CRUD
     * write, import, group-unlink or ensureId repair can round-trip them back onto disk. Uses
     * the ADR-007 wither, so a future component cannot be dropped by this strip (BR-6).
     */
    private WorkflowDefinition persist(WorkflowDefinition definition) {
        return store.save(dir, definition.id(),
                definition.withLastExecution(null, null).withTopology(List.of(), null));
    }

    private boolean hasId(WorkflowDefinition definition) {
        return definition.id() != null && !definition.id().isBlank();
    }

    private WorkflowDefinition withGeneratedId(WorkflowDefinition definition) {
        String generatedId = "wf-" + UUID.randomUUID().toString().substring(0, 8);
        return definition.withId(generatedId);
    }
}
