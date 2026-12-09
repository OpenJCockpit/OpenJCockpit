package nl.metafactory.aicontrol.controltower.persistence;

import nl.metafactory.aicontrol.controltower.domain.DiscoverySpecTemplate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DiscoverySpecTemplateRepository extends JpaRepository<DiscoverySpecTemplate, UUID> {

    List<DiscoverySpecTemplate> findAllByOrderByNameAsc();

    Optional<DiscoverySpecTemplate> findFirstByDefaultTemplateTrueOrderByCreatedAtAsc();
}
