package nl.metafactory.agents.workflow.agents;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AgentWorkflowPropertiesTest {

    @Test
    void a2aTaskPollingHasSafeDefaults() {
        var tasks = new AgentWorkflowProperties().getA2aTasks();

        assertThat(tasks.getPollInterval()).isEqualTo(Duration.ofSeconds(2));
        assertThat(tasks.getTimeout()).isEqualTo(Duration.ofHours(1));
        assertThat(tasks.getCancelTimeout()).isEqualTo(Duration.ofSeconds(60));
        assertThat(tasks.getUnreachableTimeout()).isEqualTo(Duration.ofMinutes(2));
    }

    @Test
    void a2aTaskPollingBindsFromConfiguration() {
        var source = new MapConfigurationPropertySource(Map.of(
                "openjcockpit.agent-workflows.a2a-tasks.poll-interval", "5s",
                "openjcockpit.agent-workflows.a2a-tasks.timeout", "3h",
                "openjcockpit.agent-workflows.a2a-tasks.cancel-timeout", "2m",
                "openjcockpit.agent-workflows.a2a-tasks.unreachable-timeout", "10m"));

        var props = new Binder(source).bind("openjcockpit.agent-workflows", AgentWorkflowProperties.class)
                .get();

        var tasks = props.getA2aTasks();
        assertThat(tasks.getPollInterval()).isEqualTo(Duration.ofSeconds(5));
        assertThat(tasks.getTimeout()).isEqualTo(Duration.ofHours(3));
        assertThat(tasks.getCancelTimeout()).isEqualTo(Duration.ofMinutes(2));
        assertThat(tasks.getUnreachableTimeout()).isEqualTo(Duration.ofMinutes(10));

        var replaced = new AgentWorkflowProperties.A2aTasks();
        props.setA2aTasks(replaced);
        assertThat(props.getA2aTasks()).isSameAs(replaced);
    }
}
