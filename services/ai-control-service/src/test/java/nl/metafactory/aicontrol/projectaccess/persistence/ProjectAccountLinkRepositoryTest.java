package nl.metafactory.aicontrol.projectaccess.persistence;

import nl.metafactory.aicontrol.model.Project;
import nl.metafactory.aicontrol.projectaccess.domain.ProjectAccountLink;
import nl.metafactory.aicontrol.repository.ProjectRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@DataJpaTest
@ActiveProfiles("test")
class ProjectAccountLinkRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-12-02T10:15:30Z");

    @Autowired
    private ProjectRepository projects;

    @Autowired
    private ProjectAccountLinkRepository links;

    @Test
    void findsTheProjectsAnAccountIsLinkedTo() {
        UUID alpha = newProject("Alpha");
        UUID beta = newProject("Beta");
        newProject("Gamma");
        links.saveAndFlush(ProjectAccountLink.assign(alpha, "sub-1", "Koen", "tony", NOW));
        links.saveAndFlush(ProjectAccountLink.assign(beta, "sub-1", null, "tony", NOW));
        links.saveAndFlush(ProjectAccountLink.assign(beta, "sub-2", null, "tony", NOW));

        assertThat(links.findProjectIdsByAccountId("sub-1")).containsExactlyInAnyOrder(alpha, beta);
        assertThat(links.existsByProjectIdAndAccountId(alpha, "sub-2")).isFalse();
        assertThat(links.findAllByProjectIdOrderByAssignedAtAsc(beta))
                .extracting(ProjectAccountLink::getAccountId).containsExactlyInAnyOrder("sub-1", "sub-2");
    }

    @Test
    void anAccountIsLinkedToAProjectAtMostOnce() {
        UUID alpha = newProject("Alpha");
        links.saveAndFlush(ProjectAccountLink.assign(alpha, "sub-1", null, "tony", NOW));

        assertThatThrownBy(() -> links.saveAndFlush(ProjectAccountLink.assign(alpha, "sub-1", null, "tony", NOW)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aLinkMustReferenceAnExistingProject() {
        assertThatThrownBy(() -> links.saveAndFlush(
                ProjectAccountLink.assign(UUID.randomUUID(), "sub-1", null, "tony", NOW)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private UUID newProject(String name) {
        var project = new Project();
        project.setName(name);
        return projects.saveAndFlush(project).getId();
    }
}
