package nl.metafactory.aicontrol.controltower.assistant;

import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.Assessment;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.DecompositionPlan;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.Step;
import nl.metafactory.aicontrol.controltower.domain.InterviewAnswer;
import nl.metafactory.aicontrol.controltower.domain.InterviewQuestion;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DemoDiscoveryAssistantTest {

    private final DemoDiscoveryAssistant assistant = new DemoDiscoveryAssistant();

    @Test
    void shortAnswersToRequiredQuestionsAreInadequate() {
        InterviewQuestion required = new InterviewQuestion("q", "Q?", true, 1, null);
        InterviewQuestion optional = new InterviewQuestion("q", "Q?", false, 1, null);
        assertThat(assistant.assess(required, "short", List.of()))
                .isEqualTo(new Step.Done<>(new Assessment(false, DemoDiscoveryAssistant.FOLLOW_UP)));
        assertThat(assistant.assess(required, "x".repeat(DemoDiscoveryAssistant.MIN_ADEQUATE_LENGTH), List.of()))
                .isEqualTo(new Step.Done<>(new Assessment(true, DemoDiscoveryAssistant.FOLLOW_UP)));
        assertThat(assistant.assess(optional, "", List.of()))
                .isEqualTo(new Step.Done<>(new Assessment(true, DemoDiscoveryAssistant.FOLLOW_UP)));
    }

    @Test
    void decompositionUsesTheFeatureRequestOrGoalAndChainsThreeSpecs() {
        DecompositionPlan feature = done(assistant.decompose("", List.of(
                new InterviewAnswer(InterviewAnswer.FEATURE_REQUEST, "r", "CSV export"))));
        assertThat(feature.specs()).hasSize(3);
        assertThat(feature.specs().getFirst().title()).isEqualTo("Define acceptance contract for CSV export");
        assertThat(feature.specs().get(2).dependsOnIndexes()).containsExactly(1);

        DecompositionPlan project = done(assistant.decompose("", List.of(
                new InterviewAnswer("goal", "g", "g".repeat(200)))));
        assertThat(project.specs().getFirst().title()).isEqualTo("Define acceptance contract for " + "g".repeat(140));

        assertThat(done(assistant.decompose("", List.of())).specs().getFirst().title())
                .endsWith("Project foundation");
    }

    @Test
    void thereAreNoRunsToResume() {
        assertThat(assistant.resumeAssessment("r")).isInstanceOf(Step.Failed.class);
        assertThat(assistant.resumeDecomposition("r")).isInstanceOf(Step.Failed.class);
    }

    private static DecompositionPlan done(Step<DecompositionPlan> step) {
        return ((Step.Done<DecompositionPlan>) step).value();
    }
}
