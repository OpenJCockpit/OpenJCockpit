package nl.metafactory.agents.workflow.agents;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** How workflow runs execute the catalog agents they reference. */
@Component
@ConfigurationProperties("openjcockpit.agent-workflows")
public class AgentWorkflowProperties {

    /**
     * Tenant whose agent bindings apply to local (catalog) agents in workflow runs. When unset the
     * workflow's customer id is used. A2A agents get their tenant from the caller token instead.
     */
    private String tenant;

    /** Max characters of the message sent to one agent (input + previous outputs + feedback). */
    private int maxMessageChars = 30_000;

    /** A2A agents that run as tasks (non-blocking message/send): how they are polled, bounded and stopped. */
    private A2aTasks a2aTasks = new A2aTasks();

    public String getTenant() {
        return tenant;
    }

    public void setTenant(String tenant) {
        this.tenant = tenant;
    }

    public int getMaxMessageChars() {
        return maxMessageChars;
    }

    public void setMaxMessageChars(int maxMessageChars) {
        this.maxMessageChars = maxMessageChars;
    }

    public A2aTasks getA2aTasks() {
        return a2aTasks;
    }

    public void setA2aTasks(A2aTasks a2aTasks) {
        this.a2aTasks = a2aTasks;
    }

    public static class A2aTasks {

        /** Time between two {@code tasks/get} polls. */
        private java.time.Duration pollInterval = java.time.Duration.ofSeconds(2);

        /** Longest one agent may run; then its task is cancelled and the step fails as timed out. */
        private java.time.Duration timeout = java.time.Duration.ofHours(1);

        /** After {@code tasks/cancel}: how long to wait for the task to report canceled before giving up on it. */
        private java.time.Duration cancelTimeout = java.time.Duration.ofSeconds(60);

        /** How long polls may keep failing (provider or agent briefly unreachable) before the step fails. */
        private java.time.Duration unreachableTimeout = java.time.Duration.ofMinutes(2);

        public java.time.Duration getPollInterval() {
            return pollInterval;
        }

        public void setPollInterval(java.time.Duration pollInterval) {
            this.pollInterval = pollInterval;
        }

        public java.time.Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(java.time.Duration timeout) {
            this.timeout = timeout;
        }

        public java.time.Duration getCancelTimeout() {
            return cancelTimeout;
        }

        public void setCancelTimeout(java.time.Duration cancelTimeout) {
            this.cancelTimeout = cancelTimeout;
        }

        public java.time.Duration getUnreachableTimeout() {
            return unreachableTimeout;
        }

        public void setUnreachableTimeout(java.time.Duration unreachableTimeout) {
            this.unreachableTimeout = unreachableTimeout;
        }
    }
}
