package nl.metafactory.aicontrol.controltower.assistant;

import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant;
import nl.metafactory.aicontrol.controltower.domain.InterviewAnswer;
import nl.metafactory.aicontrol.controltower.domain.InterviewQuestion;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Transparent, deterministic demonstration mode: no LLM is called and the specs are illustrative, not vetted
 * requirements. Every step finishes at once.
 */
@Component
@ConditionalOnProperty(prefix = "openjcockpit.controltower.assistant", name = "mode", havingValue = "DEMO")
public class DemoDiscoveryAssistant implements DiscoveryAssistant {

    static final int MIN_ADEQUATE_LENGTH = 25;
    static final String FOLLOW_UP =
            "Can you make this more concrete with an example, a measurable result and the boundaries of the scope?";
    private static final int MAX_GOAL = 140;

    @Override
    public Step<Assessment> assess(InterviewQuestion question, String answer, List<InterviewAnswer> history) {
        boolean adequate = !question.required() || answer.strip().length() >= MIN_ADEQUATE_LENGTH;
        return new Step.Done<>(new Assessment(adequate, FOLLOW_UP));
    }

    @Override
    public Step<DecompositionPlan> decompose(String projectContext, List<InterviewAnswer> answers) {
        String feature = answerTo(answers, InterviewAnswer.FEATURE_REQUEST, "Project foundation");
        String goal = answerTo(answers, "goal", feature);
        String shortGoal = goal.length() > MAX_GOAL ? goal.substring(0, MAX_GOAL) : goal;
        return new Step.Done<>(new DecompositionPlan(List.of(
                new SpecProposal("Define acceptance contract for " + shortGoal,
                        "Document the smallest verifiable requirements and API boundaries for: " + goal,
                        List.of("Acceptance criteria are independently testable", "Scope exclusions are documented"),
                        List.of(), List.of()),
                new SpecProposal("Implement minimum increment for " + shortGoal,
                        "Implement one end-to-end vertical slice in the project repository.",
                        List.of("An end-to-end happy-path test passes", "No unrelated code paths are changed"),
                        List.of(0), List.of()),
                new SpecProposal("Verify quality for " + shortGoal,
                        "Add failure-path tests and review quality and security implications.",
                        List.of("Negative-path tests pass", "Documentation describes the implemented behavior"),
                        List.of(1), List.of()))));
    }

    @Override
    public Step<Assessment> resumeAssessment(String runId) {
        return new Step.Failed<>("The demo assistant has no runs to resume");
    }

    @Override
    public Step<DecompositionPlan> resumeDecomposition(String runId) {
        return new Step.Failed<>("The demo assistant has no runs to resume");
    }

    private static String answerTo(List<InterviewAnswer> answers, String questionId, String fallback) {
        return answers.stream().filter(answer -> answer.questionId().equals(questionId))
                .map(InterviewAnswer::answer).findFirst().orElse(fallback);
    }
}
