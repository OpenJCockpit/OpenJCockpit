package nl.metafactory.aicontrol.controltower.app;

import nl.metafactory.aicontrol.controltower.domain.InterviewAnswer;
import nl.metafactory.aicontrol.controltower.domain.InterviewQuestion;

import java.util.List;

/**
 * Assesses interview answers and decomposes an interview into small specs. The assistant is advisory: it never
 * writes files or queues work, and the caller validates everything it returns. A step may finish at once
 * ({@link Step.Done}) or run asynchronously ({@link Step.Pending}); a pending step is resumed by its run id.
 */
public interface DiscoveryAssistant {

    /** Whether the answer meets the question's completion criteria; if not, one follow-up question. */
    record Assessment(boolean adequate, String followUpQuestion) {
    }

    /**
     * @param dependsOnIndexes      zero-based indexes of earlier proposals in the same plan
     * @param existingDependencyIds ids of specs the project already has
     */
    record SpecProposal(String title, String summary, List<String> acceptanceCriteria,
                        List<Integer> dependsOnIndexes, List<String> existingDependencyIds) {
    }

    record DecompositionPlan(List<SpecProposal> specs) {
    }

    sealed interface Step<T> {

        record Done<T>(T value) implements Step<T> {
        }

        record Pending<T>(String runId) implements Step<T> {
        }

        record Failed<T>(String reason) implements Step<T> {
        }
    }

    Step<Assessment> assess(InterviewQuestion question, String answer, List<InterviewAnswer> history);

    Step<DecompositionPlan> decompose(String projectContext, List<InterviewAnswer> answers);

    Step<Assessment> resumeAssessment(String runId);

    Step<DecompositionPlan> resumeDecomposition(String runId);
}
