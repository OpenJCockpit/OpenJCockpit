package nl.metafactory.agents.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AgentEventNodeStateTest {

    private static AgentEvent event(String agentId, String status) {
        return new AgentEvent(Instant.now(), agentId, "t", status, "");
    }

    @Test
    void anExecutionKeyNamesItsNodeAndIterationAChainAgentDoesNot() {
        var graph = event("agent_1#3", "OK");
        assertThat(graph.nodeId()).isEqualTo("agent_1");
        assertThat(graph.iteration()).isEqualTo(3);
        assertThat(event("local:architect", "OK").nodeId()).isNull();
        assertThat(event(null, "OK").nodeId()).isNull();
        var explicit = new AgentEvent(Instant.now(), "x", "t", "OK", "", "n", 2);
        assertThat(explicit.nodeId()).isEqualTo("n");
    }

    @Test
    void nodeStatesComeFromTheNewestEventOfEachNode() {
        var states = NodeRunState.fromEvents(List.of(
                event("local:ignored", "OK"),
                event("a#1", "RUNNING"), event("a#1", "OK"), event("a#2", "STOPPING"),
                event("b#1", "AWAITING_APPROVAL"), event("c#1", "FAILED"), event("d#1", "CANCELLED"),
                event("e#1", "SKIPPED"), event("f#1", "RUNNING"), event("f#1", "SKIPPED")));

        assertThat(states.get("a")).isEqualTo(new NodeRunState("RUNNING", 2));
        assertThat(states.get("b").status()).isEqualTo("AWAITING_APPROVAL");
        assertThat(states.get("c").status()).isEqualTo("FAILED");
        assertThat(states.get("d").status()).isEqualTo("FAILED");
        assertThat(states.get("e")).isEqualTo(new NodeRunState("SKIPPED", 0));
        assertThat(states.get("f")).isEqualTo(new NodeRunState("SKIPPED", 1));
        assertThat(states).doesNotContainKey("local:ignored");
    }

    @Test
    void aChainRunHasNoNodeStates() {
        assertThat(NodeRunState.fromEvents(List.of(event("local:x", "OK")))).isNull();
        var run = new AgentRun("r", "c", "s", "u", "RUNNING", Instant.now(), List.of(event("local:x", "OK")), List.of(), null, null, null, null);
        assertThat(run.nodeStates()).isNull();
        assertThat(run.withEvents(List.of(event("a#1", "OK"))).nodeStates()).containsKey("a");
    }
}
