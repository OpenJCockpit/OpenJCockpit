package nl.metafactory.agents.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GraphExecutionPropertiesTest {

    @Test
    void shipsDarkWithABoundedLoopCeiling() {
        var properties = new GraphExecutionProperties();
        assertThat(properties.isEnabled()).isFalse();
        assertThat(properties.getMaxIterationsCeiling()).isEqualTo(25);
        properties.setEnabled(true);
        properties.setMaxIterationsCeiling(5);
        assertThat(properties.isEnabled()).isTrue();
        assertThat(properties.getMaxIterationsCeiling()).isEqualTo(5);
    }
}
