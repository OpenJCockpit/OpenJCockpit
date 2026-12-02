package nl.metafactory.aicontrol.controltower.persistence;

import nl.metafactory.aicontrol.controltower.domain.DiscoverySpec;
import nl.metafactory.aicontrol.model.DiscoverySpecStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DiscoverySpecRepository extends JpaRepository<DiscoverySpec, UUID> {

    /** In creation order: the order the dependency graph keeps for ties. */
    List<DiscoverySpec> findByProjectIdOrderByOrdinalAsc(UUID projectId);

    List<DiscoverySpec> findByProjectIdAndStatus(UUID projectId, DiscoverySpecStatus status);

    Optional<DiscoverySpec> findByIdAndProjectId(UUID id, UUID projectId);
}
