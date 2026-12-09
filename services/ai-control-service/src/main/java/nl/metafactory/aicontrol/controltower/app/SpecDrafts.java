package nl.metafactory.aicontrol.controltower.app;

import nl.metafactory.aicontrol.config.ControlTowerProperties;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.DecompositionPlan;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.SpecProposal;
import nl.metafactory.aicontrol.controltower.domain.DependencyGraph;
import nl.metafactory.aicontrol.controltower.domain.DiscoverySpec;
import nl.metafactory.aicontrol.controltower.domain.DiscoverySpecTemplate;
import nl.metafactory.aicontrol.controltower.domain.Interview;
import nl.metafactory.aicontrol.controltower.domain.InterviewAnswer;
import nl.metafactory.aicontrol.controltower.domain.SpecContent;
import nl.metafactory.aicontrol.controltower.domain.SpecNaming;
import nl.metafactory.aicontrol.controltower.persistence.DiscoverySpecRepository;
import nl.metafactory.aicontrol.controltower.persistence.InterviewRepository;
import nl.metafactory.aicontrol.model.InterviewKind;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Turns an assistant's decomposition plan into DRAFT specs. Nothing the assistant returns is trusted: the plan
 * must hold 1 to {@code maxSpecsPerGeneration} proposals, each with a title, a summary and at least two acceptance
 * criteria, dependencies may point only to earlier proposals or to specs the project already has, and the result
 * must keep the project's specs a DAG.
 */
@Component
public class SpecDrafts {

    static final int MIN_CRITERIA = 2;
    private static final int MAX_TITLE = 300;

    private final DiscoverySpecRepository specs;
    private final InterviewRepository interviews;
    private final ControlTowerProperties properties;

    public SpecDrafts(DiscoverySpecRepository specs, InterviewRepository interviews,
                      ControlTowerProperties properties) {
        this.specs = specs;
        this.interviews = interviews;
        this.properties = properties;
    }

    /** What the assistant knows about the project: its project interviews and the specs it already has. */
    public String projectContext(UUID projectId) {
        StringBuilder context = new StringBuilder("PROJECT INTERVIEWS:\n");
        for (Interview interview : interviews.findByProjectIdAndKindOrderByCreatedAtAsc(projectId,
                InterviewKind.PROJECT)) {
            if (interview.isFinishedProjectInterview()) {
                for (InterviewAnswer answer : interview.getAnswers()) {
                    context.append("Q: ").append(answer.question()).append("\nA: ").append(answer.answer())
                            .append('\n');
                }
            }
        }
        context.append("KNOWN SPECS (id, status, title):\n");
        for (DiscoverySpec spec : specs.findByProjectIdOrderByOrdinalAsc(projectId)) {
            context.append(spec.getId()).append(" (").append(spec.getStatus()).append(") ")
                    .append(spec.getTitle()).append('\n');
        }
        return context.toString();
    }

    /** @throws IllegalArgumentException with a message for the dashboard when the plan is not acceptable */
    public List<DiscoverySpec> create(Interview interview, DecompositionPlan plan, DiscoverySpecTemplate template,
                                      String workflowId, String author, Instant at) {
        int max = properties.getMaxSpecsPerGeneration();
        if (plan == null || plan.specs() == null || plan.specs().isEmpty() || plan.specs().size() > max) {
            throw new IllegalArgumentException("Expected 1-" + max + " narrow specs");
        }
        List<DiscoverySpec> existing = specs.findByProjectIdOrderByOrdinalAsc(interview.getProjectId());
        Set<UUID> existingIds = existing.stream().map(DiscoverySpec::getId).collect(Collectors.toSet());
        List<UUID> ids = plan.specs().stream().map(proposal -> UUID.randomUUID()).toList();
        int nextOrdinal = existing.stream().mapToInt(DiscoverySpec::getOrdinal).max().orElse(0) + 1;
        List<DiscoverySpec> created = new ArrayList<>();
        for (int i = 0; i < plan.specs().size(); i++) {
            SpecProposal proposal = plan.specs().get(i);
            requireComplete(proposal);
            List<UUID> dependencies = new ArrayList<>();
            for (Integer predecessor : nullToEmpty(proposal.dependsOnIndexes())) {
                if (predecessor == null || predecessor < 0 || predecessor >= i) {
                    throw new IllegalArgumentException("A dependency must refer to an earlier proposal");
                }
                dependencies.add(ids.get(predecessor));
            }
            for (String reference : nullToEmpty(proposal.existingDependencyIds())) {
                UUID dependency = existingSpecId(reference, existingIds);
                dependencies.add(dependency);
            }
            String title = proposal.title().replace('\n', ' ').strip();
            title = title.length() > MAX_TITLE ? title.substring(0, MAX_TITLE) : title;
            String body = SpecContent.render(template.getContent(), ids.get(i), workflowId, title,
                    proposal.summary(), dependencies, proposal.acceptanceCriteria());
            created.add(new DiscoverySpec(ids.get(i), interview.getProjectId(), interview.getId(),
                    nextOrdinal + i, title, SpecNaming.slug(title), body, dependencies, author, at));
        }
        List<DependencyGraph.Node> all = new ArrayList<>(existing.stream().map(DependencyGraph.Node::of).toList());
        created.forEach(spec -> all.add(DependencyGraph.Node.of(spec)));
        DependencyGraph.of(all);
        return specs.saveAll(created);
    }

    private static void requireComplete(SpecProposal proposal) {
        if (blank(proposal.title()) || blank(proposal.summary()) || proposal.acceptanceCriteria() == null
                || proposal.acceptanceCriteria().size() < MIN_CRITERIA
                || proposal.acceptanceCriteria().stream().anyMatch(SpecDrafts::blank)) {
            throw new IllegalArgumentException("Every spec needs a title, a summary and at least " + MIN_CRITERIA
                    + " testable acceptance criteria");
        }
    }

    private static UUID existingSpecId(String reference, Set<UUID> existingIds) {
        try {
            UUID id = UUID.fromString(reference.strip());
            if (existingIds.contains(id)) {
                return id;
            }
        } catch (IllegalArgumentException | NullPointerException e) {
            // reported below
        }
        throw new IllegalArgumentException("The assistant referenced an unknown existing spec: " + reference);
    }

    private static <T> List<T> nullToEmpty(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
