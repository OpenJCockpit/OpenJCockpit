package nl.metafactory.agents.api;

import nl.metafactory.agents.model.RunInitiator;
import nl.metafactory.agents.policy.PolicyDecisionLogExportService;
import nl.metafactory.agents.security.SpecQueueOnBehalfOf;
import nl.metafactory.agents.workflow.WorkflowDefinitionRepository;
import nl.metafactory.agents.workflow.WorkflowDefinitionValidator;
import nl.metafactory.agents.workflow.WorkflowExecutionService;
import nl.metafactory.agents.workflow.WorkflowGraphConverter;
import nl.metafactory.agents.workflow.WorkflowGraphRunPlanner;
import nl.metafactory.agents.workflow.WorkflowGraphValidator;
import nl.metafactory.agents.workflow.WorkflowGroupRepository;
import nl.metafactory.agents.workflow.model.WorkflowGraphConversionReport;
import nl.metafactory.agents.workflow.WorkflowLastExecutionService;
import nl.metafactory.agents.workflow.WorkflowOrbValidator;
import nl.metafactory.agents.workflow.model.WorkflowDefinition;
import nl.metafactory.agents.workflow.model.WorkflowExportBundle;
import nl.metafactory.agents.workflow.model.WorkflowGraphStatus;
import nl.metafactory.agents.workflow.model.WorkflowGroup;
import nl.metafactory.agents.workflow.model.WorkflowImportResult;
import nl.metafactory.agents.workflow.model.WorkflowStartInput;
import nl.metafactory.agents.workflow.model.WorkflowStartResponse;
import nl.metafactory.common.policy.PolicyDecisionAuditEntry;
import nl.metafactory.common.security.CurrentUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@RestController
@RequestMapping("/api/workflows")
public class WorkflowController {

    private static final Logger log = LoggerFactory.getLogger(WorkflowController.class);

    private final WorkflowDefinitionRepository repository;
    private final WorkflowGroupRepository groupRepository;
    private final WorkflowExecutionService executionService;
    private final PolicyDecisionLogExportService decisionLogExportService;
    private final WorkflowDefinitionValidator validator;
    private final WorkflowOrbValidator orbValidator;
    private final WorkflowLastExecutionService lastExecutionService;
    private final WorkflowGraphValidator graphValidator;
    private final WorkflowGraphConverter graphConverter;

    public WorkflowController(WorkflowDefinitionRepository repository, WorkflowGroupRepository groupRepository,
                               WorkflowExecutionService executionService,
                               PolicyDecisionLogExportService decisionLogExportService,
                               WorkflowDefinitionValidator validator,
                               WorkflowOrbValidator orbValidator,
                               WorkflowLastExecutionService lastExecutionService,
                               WorkflowGraphValidator graphValidator,
                               WorkflowGraphConverter graphConverter) {
        this.graphValidator = graphValidator;
        this.graphConverter = graphConverter;
        this.repository = repository;
        this.groupRepository = groupRepository;
        this.executionService = executionService;
        this.decisionLogExportService = decisionLogExportService;
        this.validator = validator;
        this.orbValidator = orbValidator;
        this.lastExecutionService = lastExecutionService;
    }

    @GetMapping
    public List<WorkflowDefinition> list() {
        return lastExecutionService.withLastExecution(repository.findAll()).stream()
                .map(WorkflowController::withoutGraph).toList();
    }

    /** Exports all workflows and groups as a single JSON bundle. */
    @GetMapping("/export")
    public WorkflowExportBundle export() {
        return new WorkflowExportBundle(groupRepository.findAll(), repository.findAll());
    }

    /**
     * Imports a previously exported JSON bundle. Records are upserted by id;
     * records without an id get a generated id.
     *
     * <p>workflow-trigger-workflow-orb architecture §5.2/AC-51: structural rules (group-or-project,
     * at-least-one-agent, approval-gate placement) still reject the whole import before anything is
     * persisted, exactly as before this feature. Workflow-orb reference rules are checked
     * separately, AFTER every workflow in the bundle has been persisted — a bundle may contain
     * forward references between its own members that only resolve once the whole bundle exists in
     * the repository. Any orb reference that remains unresolved even then (present in neither the
     * bundle nor the pre-existing repository) is reported in {@link WorkflowImportResult#violations()}
     * rather than rejecting the import.
     */
    @PostMapping("/import")
    public WorkflowImportResult importBundle(@RequestBody WorkflowExportBundle bundle) {
        List<WorkflowGroup> groups = bundle.groups() != null ? bundle.groups() : List.of();
        List<WorkflowDefinition> workflows = bundle.workflows() != null ? bundle.workflows() : List.of();
        workflows.forEach(validator::validateStructuralRulesForImport);
        // Bundles that carry a graph are validated; bundles without one are converted when saved.
        workflows.stream().filter(WorkflowGraphConverter::hasGraph).forEach(w -> graphValidator.requireValid(w.graph()));
        groups.forEach(groupRepository::save);
        workflows.forEach(repository::save);
        List<String> violations = new ArrayList<>();
        for (WorkflowDefinition workflow : workflows) {
            violations.addAll(orbValidator.orbViolations(workflow));
        }
        return new WorkflowImportResult(groups.size(), workflows.size(), violations);
    }

    @GetMapping("/{id}")
    public WorkflowDefinition get(@PathVariable String id) {
        WorkflowDefinition definition = repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow not found: " + id));
        return withoutGraph(lastExecutionService.withLastExecution(definition));
    }

    /** The graph document alone; 404 when the workflow does not exist or has no graph yet. */
    @GetMapping("/{id}/graph")
    public Map<String, Object> getGraph(@PathVariable String id) {
        Map<String, Object> graph = findExisting(id).graph();
        if (graph == null || graph.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow has no graph: " + id);
        }
        return graph;
    }

    /**
     * Replaces the graph document after schema and structural validation (spec section 6).
     */
    @PutMapping("/{id}/graph")
    public Map<String, Object> putGraph(@PathVariable String id, @RequestBody Map<String, Object> graph) {
        if (graph == null || graph.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A graph document must not be empty");
        }
        graphValidator.requireValid(graph);
        WorkflowDefinition existing = findExisting(id);
        WorkflowGraphStatus status = existing.graphStatus() != null
                ? existing.graphStatus() : WorkflowGraphStatus.CONVERTED;
        WorkflowDefinition updated = existing.withGraph(graph, status);
        // Write one, read both (R1): a graph the run loop can execute is mirrored into the linear fields, so
        // anything still reading agentIds/approvalGate agrees with the graph. A graph that is not a chain
        // keeps the last linear fields; it cannot be started (WorkflowExecutionService refuses it).
        var plan = WorkflowGraphRunPlanner.plan(graph);
        if (plan.executable()) {
            updated = updated.withTopology(plan.agentIds(), plan.approvalGate());
        }
        return repository.save(updated).graph();
    }

    /**
     * Admin conversion report (spec section 5, step 2). With {@code dryRun=true} (the default)
     * nothing is written; otherwise every workflow without a graph is converted and saved.
     */
    @PostMapping("/convert-to-graph")
    public List<WorkflowGraphConversionReport> convertToGraph(@RequestParam(defaultValue = "true") boolean dryRun) {
        List<WorkflowGraphConversionReport> report = new ArrayList<>();
        for (WorkflowDefinition definition : repository.findAll()) {
            if (WorkflowGraphConverter.hasGraph(definition)) {
                report.add(new WorkflowGraphConversionReport(definition.id(), "ALREADY_CONVERTED",
                        definition.graphStatus(), List.of()));
                continue;
            }
            var result = graphConverter.fromLinear(definition);
            if (!dryRun) {
                repository.save(definition.withGraph(result.graph(), result.status()));
            }
            report.add(new WorkflowGraphConversionReport(definition.id(), "CONVERTED", result.status(), result.warnings()));
        }
        return report;
    }

    private WorkflowDefinition findExisting(String id) {
        return repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow not found: " + id));
    }

    /** List and single-workflow responses carry the status but never the (large) graph document. */
    private static WorkflowDefinition withoutGraph(WorkflowDefinition definition) {
        return definition.graph() == null ? definition : definition.withGraph(null, definition.graphStatus());
    }

    private static boolean topologyDiffers(WorkflowDefinition existing, WorkflowDefinition incoming) {
        return !Objects.equals(existing.agentIds(), incoming.agentIds())
                || !Objects.equals(existing.approvalGate(), incoming.approvalGate());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public WorkflowDefinition create(@RequestBody WorkflowDefinition definition) {
        validator.validateForWrite(definition);
        // The graph is written only through PUT /{id}/graph or an import, never through the linear body.
        return withoutGraph(repository.save(definition.withGraph(null, null)));
    }

    @PutMapping("/{id}")
    public WorkflowDefinition update(@PathVariable String id, @RequestBody WorkflowDefinition definition) {
        validator.validateForWrite(definition);
        WorkflowDefinition existing = findExisting(id);
        // A linear write must not wipe the stored graph: the dashboard's body carries none. While the graph
        // is still the plain conversion of the old linear fields, it is regenerated from the new ones so the
        // two never diverge; a graph that was edited as a graph is kept (spec risk R1, enforced in P3.3).
        boolean pureConversion = existing.graph() != null
                && existing.graph().equals(graphConverter.fromLinear(existing).graph());
        if (existing.graph() != null && !pureConversion && topologyDiffers(existing, definition)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Workflow '" + id + "' is defined by its graph; "
                    + "change its agents or approval gate through PUT /api/workflows/" + id + "/graph");
        }
        return withoutGraph(repository.save(pureConversion
                ? definition.withGraph(null, null)
                : definition.withGraph(existing.graph(), existing.graphStatus())));
    }

    /**
     * workflow-trigger-workflow-orb architecture §5.2/AC-08: refuses the delete when another
     * workflow still references {@code id} via a workflow orb, naming the referrer(s), instead of
     * silently leaving those orbs dangling.
     */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        List<String> referencedBy = orbValidator.referencedBy(id);
        if (!referencedBy.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Cannot delete workflow '" + id + "': it is still referenced by workflow orb(s) in: " + referencedBy);
        }
        repository.deleteById(id);
    }

    /**
     * workflow-trigger-workflow-orb architecture §6.2/AC-45: identity always comes from the
     * caller's JWT — never a request field — mirroring the existing
     * {@code preferred_username}/{@code sub} pattern in {@code ApprovalGateController}. A
     * client-supplied actor would be trivially spoofable. The one exception is the spec-queue runner: its
     * token (signed by ai-control-service) names the user who queued the item, and the run is that user's.
     */
    @PostMapping("/{id}/start")
    public WorkflowStartResponse start(@PathVariable String id,
                                       @RequestBody(required = false) WorkflowStartInput input) {
        RunInitiator initiator = SpecQueueOnBehalfOf.current()
                .map(user -> {
                    log.info("workflow.start.spec-queue workflowId={} onBehalfOf={}", id, user.username());
                    return RunInitiator.human(user.username(), user.subject());
                })
                .orElseGet(() -> RunInitiator.human(CurrentUser.username(), CurrentUser.subject()));
        return executionService.startWorkflow(id, input != null ? input : WorkflowStartInput.empty(), initiator);
    }

    @GetMapping("/{id}/decision-logs")
    public List<PolicyDecisionAuditEntry> decisionLogs(@PathVariable String id, DecisionLogQuery query) {
        return decisionLogExportService.exportDecisionLogsForWorkflow(id, query.toFilter());
    }
}
