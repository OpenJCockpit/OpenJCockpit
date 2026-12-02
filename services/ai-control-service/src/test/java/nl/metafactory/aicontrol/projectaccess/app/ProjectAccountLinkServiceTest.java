package nl.metafactory.aicontrol.projectaccess.app;

import nl.metafactory.aicontrol.model.ProjectAccountLinkDto;
import nl.metafactory.aicontrol.model.ProjectAccountLinkRequest;
import nl.metafactory.aicontrol.projectaccess.app.ProjectAccountLinkException.Code;
import nl.metafactory.aicontrol.projectaccess.domain.ProjectAccountLink;
import nl.metafactory.aicontrol.projectaccess.persistence.ProjectAccountLinkRepository;
import nl.metafactory.aicontrol.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProjectAccountLinkServiceTest {

    private static final UUID PROJECT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-02T10:15:30Z");

    private final ProjectAccountLinkRepository links = mock(ProjectAccountLinkRepository.class);
    private final ProjectRepository projects = mock(ProjectRepository.class);
    private final ProjectAccountLinkService service =
            new ProjectAccountLinkService(links, projects, Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void projectExists() {
        when(projects.existsById(PROJECT)).thenReturn(true);
    }

    @Test
    void listsTheLinkedAccountsOfAProject() {
        when(links.findAllByProjectIdOrderByAssignedAtAsc(PROJECT))
                .thenReturn(List.of(ProjectAccountLink.assign(PROJECT, "sub-1", "Koen", "tony", NOW)));

        assertThat(service.list(PROJECT))
                .containsExactly(new ProjectAccountLinkDto("sub-1", "Koen", "tony", NOW));
    }

    @Test
    void assignsANormalisedLinkAttributedToTheAdministrator() {
        ProjectAccountLinkDto dto = service.assign(PROJECT, new ProjectAccountLinkRequest("  sub-1 ", "  "), "tony");

        var saved = ArgumentCaptor.forClass(ProjectAccountLink.class);
        verify(links).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getProjectId()).isEqualTo(PROJECT);
        assertThat(saved.getValue().getAccountId()).isEqualTo("sub-1");
        assertThat(saved.getValue().getDisplayName()).isNull();
        assertThat(dto).isEqualTo(new ProjectAccountLinkDto("sub-1", null, "tony", NOW));
    }

    @Test
    void refusesToLinkAnAccountTwice() {
        when(links.existsByProjectIdAndAccountId(PROJECT, "sub-1")).thenReturn(true);

        assertThatThrownBy(() -> service.assign(PROJECT, new ProjectAccountLinkRequest("sub-1", null), "tony"))
                .isInstanceOfSatisfying(ProjectAccountLinkException.class,
                        e -> assertThat(e.getCode()).isEqualTo(Code.ACCOUNT_ALREADY_LINKED));
        verify(links, never()).saveAndFlush(any());
    }

    @Test
    void reportsAConcurrentDuplicateAsAlreadyLinked() {
        when(links.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("uq_project_account_links"));

        assertThatThrownBy(() -> service.assign(PROJECT, new ProjectAccountLinkRequest("sub-1", null), "tony"))
                .isInstanceOfSatisfying(ProjectAccountLinkException.class,
                        e -> assertThat(e.getCode()).isEqualTo(Code.ACCOUNT_ALREADY_LINKED));
    }

    @Test
    void revokesAnExistingLink() {
        var link = ProjectAccountLink.assign(PROJECT, "sub-1", null, "tony", NOW);
        when(links.findByProjectIdAndAccountId(PROJECT, "sub-1")).thenReturn(Optional.of(link));

        service.revoke(PROJECT, "sub-1", "tony");

        verify(links).delete(link);
    }

    @Test
    void revokingAnUnknownLinkIsNotFound() {
        assertThatThrownBy(() -> service.revoke(PROJECT, "sub-1", "tony"))
                .isInstanceOfSatisfying(ProjectAccountLinkException.class,
                        e -> assertThat(e.getCode()).isEqualTo(Code.LINK_NOT_FOUND));
    }

    @Test
    void everyUseCaseRequiresAnExistingProject() {
        UUID unknown = UUID.randomUUID();

        assertThatThrownBy(() -> service.list(unknown)).isInstanceOfSatisfying(ProjectAccountLinkException.class,
                e -> assertThat(e.getCode()).isEqualTo(Code.PROJECT_NOT_FOUND));
        assertThatThrownBy(() -> service.assign(unknown, new ProjectAccountLinkRequest("sub-1", null), "tony"))
                .isInstanceOfSatisfying(ProjectAccountLinkException.class,
                        e -> assertThat(e.getCode()).isEqualTo(Code.PROJECT_NOT_FOUND));
        assertThatThrownBy(() -> service.revoke(unknown, "sub-1", "tony"))
                .isInstanceOfSatisfying(ProjectAccountLinkException.class,
                        e -> assertThat(e.getCode()).isEqualTo(Code.PROJECT_NOT_FOUND));
    }
}
