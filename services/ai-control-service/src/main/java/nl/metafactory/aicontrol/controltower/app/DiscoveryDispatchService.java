package nl.metafactory.aicontrol.controltower.app;

import nl.metafactory.aicontrol.controltower.domain.DependencyGraph;
import nl.metafactory.aicontrol.controltower.domain.DiscoverySpec;
import nl.metafactory.aicontrol.controltower.persistence.DiscoverySpecRepository;
import nl.metafactory.aicontrol.controltower.ranking.DispatchRanking;
import nl.metafactory.aicontrol.model.DispatchOutcomeDto;
import nl.metafactory.aicontrol.model.DispatchProposalItemDto;
import nl.metafactory.aicontrol.model.DispatchResult;
import nl.metafactory.aicontrol.model.Project;
import nl.metafactory.aicontrol.model.SpecQueueEnqueueRequest;
import nl.metafactory.aicontrol.model.SpecQueueItemDto;
import nl.metafactory.aicontrol.specqueue.app.CurrentActor;
import nl.metafactory.aicontrol.specqueue.app.SpecQueueException;
import nl.metafactory.aicontrol.specqueue.app.SpecQueueService;
import nl.metafactory.common.security.CurrentUser;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Proposes ready specs (APPROVED, every dependency DONE) in ranked order and dispatches them to the project's spec
 * queue. The spec queue only accepts a spec file that is on the base branch, which is how a spec branch that is not
 * merged yet is detected. Dispatch stops at the first spec that is not queued, so the order is never broken.
 */
@Service
public class DiscoveryDispatchService {

    private final DiscoverySpecService specService;
    private final DiscoverySpecRepository specs;
    private final DiscoveryProjects projects;
    private final DiscoveryPolicyGuard policies;
    private final DispatchRanking ranking;
    private final SpecQueueService specQueue;
    private final Clock clock;

    public DiscoveryDispatchService(DiscoverySpecService specService, DiscoverySpecRepository specs,
                                    DiscoveryProjects projects, DiscoveryPolicyGuard policies,
                                    DispatchRanking ranking, SpecQueueService specQueue,
                                    ObjectProvider<Clock> clock) {
        this.specService = specService;
        this.specs = specs;
        this.projects = projects;
        this.policies = policies;
        this.ranking = ranking;
        this.specQueue = specQueue;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    public List<DispatchProposalItemDto> proposal(UUID projectId) {
        DependencyGraph.Graph graph = specService.currentGraph(projectId);
        Map<UUID, Integer> positions = new HashMap<>();
        for (int i = 0; i < graph.topologicalOrder().size(); i++) {
            positions.put(graph.topologicalOrder().get(i), i);
        }
        Set<UUID> ready = graph.nodes().stream().filter(DependencyGraph.GraphNode::ready)
                .map(DependencyGraph.GraphNode::id).collect(Collectors.toSet());
        return specs.findByProjectIdOrderByOrdinalAsc(projectId).stream()
                .filter(spec -> ready.contains(spec.getId()))
                .map(spec -> {
                    DispatchRanking.Rank rank = ranking.rank(spec);
                    return new DispatchProposalItemDto(spec.getId(), spec.getTitle(), spec.getSpecFile(),
                            rank.score(), rank.reason());
                })
                .sorted(Comparator.comparingInt(DispatchProposalItemDto::priority).reversed()
                        .thenComparingInt(item -> positions.get(item.specId())))
                .toList();
    }

    /** Serialized: two concurrent dispatches of the same project would race for the same specs. */
    public synchronized List<DispatchOutcomeDto> dispatch(UUID projectId, String workflowId) {
        Project project = projects.requireActive(projectId);
        List<DispatchProposalItemDto> ready = proposal(projectId);
        policies.check(DiscoveryPolicyGuard.DISPATCH, projectId, project.getName(), workflowId,
                Map.of("specCount", ready.size(),
                        "specIds", ready.stream().map(item -> item.specId().toString()).toList()));
        CurrentActor actor = CurrentActor.fromSecurityContext();
        List<DispatchOutcomeDto> outcomes = new ArrayList<>();
        for (DispatchProposalItemDto candidate : ready) {
            DiscoverySpec spec = specs.findByIdAndProjectId(candidate.specId(), projectId).orElseThrow();
            try {
                SpecQueueItemDto item = specQueue.enqueue(projectId,
                        new SpecQueueEnqueueRequest(spec.getSpecFile(), workflowId, false), actor);
                spec.dispatch(item.id(), CurrentUser.username(), clock.instant());
                specs.save(spec);
                outcomes.add(new DispatchOutcomeDto(spec.getId(), DispatchResult.QUEUED, item.id(), null));
            } catch (SpecQueueException e) {
                outcomes.add(e.getCode() == SpecQueueException.Code.SPEC_FILE_NOT_FOUND
                        ? new DispatchOutcomeDto(spec.getId(), DispatchResult.NOT_ON_BASE_BRANCH, null,
                        "specs/" + spec.getSpecFile() + " is not on the base branch yet: merge branch "
                                + spec.getBranch() + " first")
                        : new DispatchOutcomeDto(spec.getId(), DispatchResult.REJECTED, null,
                        e.getCode() + ": " + e.getMessage()));
                break;
            }
        }
        return outcomes;
    }
}
