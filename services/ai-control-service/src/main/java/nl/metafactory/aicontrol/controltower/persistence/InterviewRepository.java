package nl.metafactory.aicontrol.controltower.persistence;

import nl.metafactory.aicontrol.controltower.domain.Interview;
import nl.metafactory.aicontrol.model.InterviewKind;
import nl.metafactory.aicontrol.model.InterviewStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InterviewRepository extends JpaRepository<Interview, UUID> {

    List<Interview> findByProjectIdOrderByCreatedAtAsc(UUID projectId);

    List<Interview> findByProjectIdAndKindOrderByCreatedAtAsc(UUID projectId, InterviewKind kind);

    Optional<Interview> findByIdAndProjectId(UUID id, UUID projectId);

    boolean existsByTemplateId(UUID templateId);

    /** Interviews in progress index into their template's questions, so the template must not change. */
    boolean existsByTemplateIdAndStatusIn(UUID templateId, Collection<InterviewStatus> statuses);
}
