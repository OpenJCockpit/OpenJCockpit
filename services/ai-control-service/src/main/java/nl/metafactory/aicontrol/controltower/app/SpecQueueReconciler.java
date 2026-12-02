package nl.metafactory.aicontrol.controltower.app;

import nl.metafactory.aicontrol.controltower.domain.DiscoverySpec;
import nl.metafactory.aicontrol.controltower.persistence.DiscoverySpecRepository;
import nl.metafactory.aicontrol.model.DiscoverySpecStatus;
import nl.metafactory.aicontrol.model.SpecQueueItemStatus;
import nl.metafactory.aicontrol.specqueue.domain.SpecQueueItem;
import nl.metafactory.aicontrol.specqueue.persistence.SpecQueueItemRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Follows dispatched specs in the spec queue: a spec is DONE once its queue item is merged (or completed without
 * changes), and APPROVED again (so it can be dispatched anew) when the item was skipped, cancelled or removed.
 * A FAILED item keeps the spec DISPATCHED: the queue's retry or skip decides.
 */
@Component
public class SpecQueueReconciler {

    private static final Set<SpecQueueItemStatus> LANDED =
            Set.of(SpecQueueItemStatus.MERGED, SpecQueueItemStatus.COMPLETED_NO_CHANGES);
    private static final Set<SpecQueueItemStatus> DROPPED =
            Set.of(SpecQueueItemStatus.SKIPPED, SpecQueueItemStatus.CANCELLED, SpecQueueItemStatus.REMOVED);

    private final DiscoverySpecRepository specs;
    private final SpecQueueItemRepository queueItems;
    private final Clock clock;

    public SpecQueueReconciler(DiscoverySpecRepository specs, SpecQueueItemRepository queueItems,
                               ObjectProvider<Clock> clock) {
        this.specs = specs;
        this.queueItems = queueItems;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Transactional
    public void reconcile(UUID projectId) {
        Instant now = clock.instant();
        for (DiscoverySpec spec : specs.findByProjectIdAndStatus(projectId, DiscoverySpecStatus.DISPATCHED)) {
            Optional<SpecQueueItemStatus> item = queueItems.findByIdAndProjectId(spec.getQueueItemId(), projectId)
                    .map(SpecQueueItem::getStatus);
            if (item.filter(LANDED::contains).isPresent()) {
                spec.markDone(now);
            } else if (item.filter(DROPPED::contains).isPresent()) {
                spec.returnToApproved(now);
            }
        }
    }
}
