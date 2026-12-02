package nl.metafactory.common.policy;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DiscoveryDecisionRecordsTest {

    @Test
    void requestAndResultCarryTheirValues() {
        DiscoveryDecisionRequest request = new DiscoveryDecisionRequest("discovery.spec.approve", "p-1", "Project",
                null, Map.of("acceptanceCriteriaCount", 2));
        assertThat(request.action()).isEqualTo("discovery.spec.approve");
        assertThat(request.projectId()).isEqualTo("p-1");
        assertThat(request.projectName()).isEqualTo("Project");
        assertThat(request.workflowId()).isNull();
        assertThat(request.attributes()).containsEntry("acceptanceCriteriaCount", 2);

        DiscoveryDecisionResult result = new DiscoveryDecisionResult(false, "frozen", true);
        assertThat(result.allowed()).isFalse();
        assertThat(result.reason()).isEqualTo("frozen");
        assertThat(result.policyUnavailable()).isTrue();
    }
}
