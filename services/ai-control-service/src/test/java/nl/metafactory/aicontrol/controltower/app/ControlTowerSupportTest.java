package nl.metafactory.aicontrol.controltower.app;

import nl.metafactory.aicontrol.config.ControlTowerProperties;
import nl.metafactory.aicontrol.config.ControlTowerProperties.AssistantMode;
import nl.metafactory.aicontrol.config.ControlTowerProperties.RankingProvider;
import nl.metafactory.aicontrol.controltower.persistence.DiscoverySpecTemplateRepository;
import nl.metafactory.aicontrol.controltower.persistence.InterviewTemplateRepository;
import nl.metafactory.aicontrol.controltower.web.ControlTowerController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;

import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ControlTowerSupportTest {

    @Test
    void propertiesHaveSafeDefaultsAndCanBeChanged() {
        ControlTowerProperties properties = new ControlTowerProperties();
        assertThat(properties.getDefaultWorkflowId()).isEqualTo("wf-spec-implement");
        assertThat(properties.getMaxSpecsPerGeneration()).isEqualTo(6);
        assertThat(properties.getAssistant().getMode()).isEqualTo(AssistantMode.EMBABEL);
        assertThat(properties.getAssistant().getAssessWorkflowId()).isEqualTo("wf-discovery-assess");
        assertThat(properties.getAssistant().getRunTimeout()).isEqualTo(Duration.ofMinutes(30));
        assertThat(properties.getRanking().getProvider()).isEqualTo(RankingProvider.DETERMINISTIC);
        assertThat(properties.getRanking().getConnectTimeout()).isEqualTo(Duration.ofSeconds(5));

        properties.setDefaultWorkflowId("wf");
        properties.setAssistant(new ControlTowerProperties.Assistant());
        properties.getAssistant().setMode(AssistantMode.DEMO);
        properties.getAssistant().setAssessWorkflowId("a");
        properties.getAssistant().setRunTimeout(Duration.ofSeconds(1));
        properties.setRanking(new ControlTowerProperties.Ranking());
        properties.getRanking().setConnectTimeout(Duration.ofSeconds(1));
        assertThat(properties.getDefaultWorkflowId()).isEqualTo("wf");
        assertThat(properties.getAssistant().getMode()).isEqualTo(AssistantMode.DEMO);
        assertThat(properties.getAssistant().getAssessWorkflowId()).isEqualTo("a");
        assertThat(properties.getAssistant().getRunTimeout()).isEqualTo(Duration.ofSeconds(1));
        assertThat(properties.getRanking().getConnectTimeout()).isEqualTo(Duration.ofSeconds(1));
    }

    @Test
    @SuppressWarnings("unchecked")
    void builtInTemplatesAreSeededOnlyIntoAnEmptyInstallation() {
        InterviewTemplateRepository templates = mock(InterviewTemplateRepository.class);
        DiscoverySpecTemplateRepository specTemplates = mock(DiscoverySpecTemplateRepository.class);
        ObjectProvider<Clock> clock = mock(ObjectProvider.class);
        when(clock.getIfAvailable(any())).thenReturn(Clock.systemUTC());
        BuiltInDiscoveryTemplates seeder = new BuiltInDiscoveryTemplates(templates, specTemplates, clock);

        when(templates.count()).thenReturn(2L);
        when(specTemplates.count()).thenReturn(1L);
        seeder.run(null);
        verify(templates, never()).save(any());
        verify(specTemplates, never()).save(any());

        when(templates.count()).thenReturn(0L);
        when(specTemplates.count()).thenReturn(0L);
        seeder.run(null);
        verify(templates, times(2)).save(any());
        verify(specTemplates).save(any());
        assertThat(BuiltInDiscoveryTemplates.read(BuiltInDiscoveryTemplates.SPEC_TEMPLATE_RESOURCE))
                .contains("{{SPEC_ID}}", "{{ACCEPTANCE_CRITERIA}}");
        assertThatThrownBy(() -> BuiltInDiscoveryTemplates.read("controltower/missing.md"))
                .isInstanceOf(UncheckedIOException.class);
    }

    @Test
    void anErrorWithoutAMessageIsReportedByItsCode() {
        ControlTowerController controller = new ControlTowerController(null, null, null, null);
        var blank = controller.handleControlTowerException(
                new ControlTowerException(ControlTowerException.Code.INTERVIEW_BUSY, " "));
        assertThat(blank.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blank.getBody().message()).isEqualTo("INTERVIEW_BUSY");
        var none = controller.handleControlTowerException(
                new ControlTowerException(ControlTowerException.Code.SPEC_NOT_FOUND, null));
        assertThat(none.getBody().message()).isEqualTo("SPEC_NOT_FOUND");
    }
}
