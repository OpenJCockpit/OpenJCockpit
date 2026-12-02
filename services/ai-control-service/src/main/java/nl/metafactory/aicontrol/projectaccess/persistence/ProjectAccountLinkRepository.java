package nl.metafactory.aicontrol.projectaccess.persistence;

import nl.metafactory.aicontrol.projectaccess.domain.ProjectAccountLink;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface ProjectAccountLinkRepository extends JpaRepository<ProjectAccountLink, UUID> {

    List<ProjectAccountLink> findAllByProjectIdOrderByAssignedAtAsc(UUID projectId);

    Optional<ProjectAccountLink> findByProjectIdAndAccountId(UUID projectId, String accountId);

    boolean existsByProjectIdAndAccountId(UUID projectId, String accountId);

    @Query("select l.projectId from ProjectAccountLink l where l.accountId = :accountId")
    Set<UUID> findProjectIdsByAccountId(String accountId);
}
