package nl.metafactory.common.agentruntime;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class AgentRuntimeRegistrationTest {

    @Test
    void bothSidesAgreeOnTheJson() {
        var json = JsonMapper.builder().build();
        var registration = new AgentRuntimeRegistration("Agent runtime", "http://runtime:8082");

        String written = json.writeValueAsString(registration);

        assertThat(written).isEqualTo("{\"name\":\"Agent runtime\",\"baseUrl\":\"http://runtime:8082\"}");
        assertThat(json.readValue(written, AgentRuntimeRegistration.class)).isEqualTo(registration);
        assertThat(AgentRuntimeApi.RUNTIME_REGISTRATION).isEqualTo("/internal/agent-runtime/v1/runtimes/{runtimeId}");
    }
}
