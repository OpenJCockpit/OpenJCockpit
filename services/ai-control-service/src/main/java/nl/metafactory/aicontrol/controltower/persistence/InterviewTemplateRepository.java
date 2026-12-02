package nl.metafactory.aicontrol.controltower.persistence;

import nl.metafactory.aicontrol.controltower.domain.InterviewTemplate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface InterviewTemplateRepository extends JpaRepository<InterviewTemplate, UUID> {

    List<InterviewTemplate> findAllByOrderByNameAsc();
}
