package nl.metafactory.agents.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Graph execution (graph-execution spec sections 9 and 14): the dark-launch flag and the server-side loop ceiling. */
@Component
@ConfigurationProperties("workflow.graph-execution")
public class GraphExecutionProperties {

    /** Off in the first release: a graph the linear loop cannot run stays blocked as "not executable yet". */
    private boolean enabled;

    /** Hard ceiling on the executions of one node, whatever the graph's own {@code settings.maxIterations} says. */
    private int maxIterationsCeiling = 25;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getMaxIterationsCeiling() {
        return maxIterationsCeiling;
    }

    public void setMaxIterationsCeiling(int maxIterationsCeiling) {
        this.maxIterationsCeiling = maxIterationsCeiling;
    }
}
