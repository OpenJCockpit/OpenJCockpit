package nl.metafactory.aicontrol.controltower.app;

import nl.metafactory.aicontrol.config.ControlTowerProperties;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.Assessment;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.DecompositionPlan;
import nl.metafactory.aicontrol.controltower.app.DiscoveryAssistant.Step;
import nl.metafactory.aicontrol.controltower.domain.DiscoverySpecTemplate;
import nl.metafactory.aicontrol.controltower.domain.Interview;
import nl.metafactory.aicontrol.controltower.domain.InterviewQuestion;
import nl.metafactory.aicontrol.controltower.domain.InterviewTemplate;
import nl.metafactory.aicontrol.controltower.persistence.InterviewRepository;
import nl.metafactory.aicontrol.model.DiscoverySpecGenerationRequest;
import nl.metafactory.aicontrol.model.InterviewDto;
import nl.metafactory.aicontrol.model.InterviewKind;
import nl.metafactory.aicontrol.model.InterviewStartRequest;
import nl.metafactory.aicontrol.model.InterviewStatus;
import nl.metafactory.common.security.CurrentUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.EMBABEL_UNAVAILABLE;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.INTERVIEW_BUSY;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.INTERVIEW_NOT_ACTIVE;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.INTERVIEW_NOT_COMPLETE;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.INTERVIEW_NOT_FOUND;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.PROJECT_INTERVIEW_REQUIRED;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.TEMPLATE_KIND_MISMATCH;

/**
 * Runs discovery interviews: start, answer (assessed by the {@link DiscoveryAssistant}, with bounded follow-ups)
 * and spec generation. An assistant step that runs asynchronously leaves the interview ASSESSING or GENERATING;
 * reading the interview picks up the run's result, or gives up after the configured run timeout.
 */
@Service
public class InterviewService {

    private static final Logger log = LoggerFactory.getLogger(InterviewService.class);

    private final InterviewRepository interviews;
    private final DiscoveryTemplateService templates;
    private final DiscoveryProjects projects;
    private final DiscoveryAssistant assistant;
    private final SpecDrafts drafts;
    private final ControlTowerProperties properties;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public InterviewService(InterviewRepository interviews, DiscoveryTemplateService templates,
                            DiscoveryProjects projects, DiscoveryAssistant assistant, SpecDrafts drafts,
                            ControlTowerProperties properties, PlatformTransactionManager transactionManager,
                            ObjectProvider<Clock> clock) {
        this.interviews = interviews;
        this.templates = templates;
        this.projects = projects;
        this.assistant = assistant;
        this.drafts = drafts;
        this.properties = properties;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    public InterviewDto start(UUID projectId, InterviewStartRequest request) {
        return transaction.execute(status -> {
            projects.requireActive(projectId);
            InterviewTemplate template = templates.requireTemplate(request.templateId());
            boolean feature = request.featureRequest() != null && !request.featureRequest().isBlank();
            if (feature && interviews.findByProjectIdAndKindOrderByCreatedAtAsc(projectId, InterviewKind.PROJECT)
                    .stream().noneMatch(Interview::isFinishedProjectInterview)) {
                throw new ControlTowerException(PROJECT_INTERVIEW_REQUIRED,
                        "Complete a project interview before feature discovery");
            }
            if (template.getKind() != (feature ? InterviewKind.FEATURE : InterviewKind.PROJECT)) {
                throw new ControlTowerException(TEMPLATE_KIND_MISMATCH, "A " + template.getKind()
                        + " template cannot be used for a " + (feature ? "feature" : "project") + " interview");
            }
            Interview interview = new Interview(projectId, template, request.featureRequest(),
                    CurrentUser.username(), clock.instant());
            return ControlTowerDtoMapper.toDto(interviews.save(interview));
        });
    }

    public List<InterviewDto> list(UUID projectId) {
        projects.require(projectId);
        return interviews.findByProjectIdOrderByCreatedAtAsc(projectId).stream()
                .map(this::refreshed).map(ControlTowerDtoMapper::toDto).toList();
    }

    public InterviewDto get(UUID projectId, UUID interviewId) {
        projects.require(projectId);
        return ControlTowerDtoMapper.toDto(refreshed(require(projectId, interviewId)));
    }

    public InterviewDto answer(UUID projectId, UUID interviewId, String answer) {
        return inTransaction(() -> {
            projects.requireActive(projectId);
            Interview interview = require(projectId, interviewId);
            if (interview.getStatus() != InterviewStatus.ACTIVE) {
                throw new ControlTowerException(INTERVIEW_NOT_ACTIVE, "The interview is " + interview.getStatus()
                        + " and does not take answers");
            }
            List<InterviewQuestion> questions = templates.requireTemplate(interview.getTemplateId()).getQuestions();
            Instant now = clock.instant();
            InterviewQuestion question = interview.recordAnswer(questions, answer, now);
            switch (assistant.assess(question, answer.strip(), interview.getAnswers())) {
                case Step.Done<Assessment> done -> interview.applyAssessment(questions, done.value().adequate(),
                        done.value().followUpQuestion(), now);
                case Step.Pending<Assessment> pending -> interview.awaitAssessment(pending.runId(), now);
                case Step.Failed<Assessment> failed -> throw new ControlTowerException(EMBABEL_UNAVAILABLE,
                        failed.reason());
            }
            return ControlTowerDtoMapper.toDto(interviews.saveAndFlush(interview));
        });
    }

    public InterviewDto generate(UUID projectId, UUID interviewId, DiscoverySpecGenerationRequest request) {
        return inTransaction(() -> {
            projects.requireActive(projectId);
            Interview interview = require(projectId, interviewId);
            if (interview.getStatus() != InterviewStatus.COMPLETE) {
                throw new ControlTowerException(INTERVIEW_NOT_COMPLETE, "Only a completed interview can generate "
                        + "specs; this one is " + interview.getStatus());
            }
            DiscoverySpecTemplate template = templates.requireSpecTemplate(
                    request == null ? null : request.specTemplateId());
            String workflowId = request == null || request.workflowId() == null || request.workflowId().isBlank()
                    ? properties.getDefaultWorkflowId() : request.workflowId().strip();
            Instant now = clock.instant();
            switch (assistant.decompose(drafts.projectContext(projectId), interview.getAnswers())) {
                case Step.Done<DecompositionPlan> done ->
                        applyPlan(interview, done.value(), template, workflowId, now);
                case Step.Pending<DecompositionPlan> pending ->
                        interview.awaitGeneration(pending.runId(), template.getId(), workflowId, now);
                case Step.Failed<DecompositionPlan> failed -> throw new ControlTowerException(EMBABEL_UNAVAILABLE,
                        failed.reason());
            }
            return ControlTowerDtoMapper.toDto(interviews.saveAndFlush(interview));
        });
    }

    /** The interview with the result of a finished assistant run applied; unchanged when nothing is pending. */
    private Interview refreshed(Interview interview) {
        if (interview.getStatus() != InterviewStatus.ASSESSING
                && interview.getStatus() != InterviewStatus.GENERATING) {
            return interview;
        }
        try {
            return transaction.execute(status -> resolve(require(interview.getProjectId(), interview.getId())));
        } catch (OptimisticLockingFailureException e) {
            // A concurrent read resolved the same run first.
            return require(interview.getProjectId(), interview.getId());
        }
    }

    private Interview resolve(Interview interview) {
        Instant now = clock.instant();
        boolean timedOut = interview.getUpdatedAt().plus(properties.getAssistant().getRunTimeout()).isBefore(now);
        String timeout = "The discovery assistant did not answer in time; try again";
        if (interview.getStatus() == InterviewStatus.ASSESSING) {
            switch (resume(() -> assistant.resumeAssessment(interview.getAssistantRunId()))) {
                case Step.Done<Assessment> done -> interview.applyAssessment(
                        templates.requireTemplate(interview.getTemplateId()).getQuestions(),
                        done.value().adequate(), done.value().followUpQuestion(), now);
                case Step.Failed<Assessment> failed -> interview.rejectAssessment(failed.reason(), now);
                case Step.Pending<Assessment> pending -> {
                    if (timedOut) {
                        interview.rejectAssessment(timeout, now);
                    }
                }
            }
        } else if (interview.getStatus() == InterviewStatus.GENERATING) {
            switch (resume(() -> assistant.resumeDecomposition(interview.getAssistantRunId()))) {
                case Step.Done<DecompositionPlan> done -> applyPlan(interview, done.value(),
                        templates.requireSpecTemplate(interview.getGenerationTemplateId()),
                        interview.getGenerationWorkflowId(), now);
                case Step.Failed<DecompositionPlan> failed -> interview.generationFailed(failed.reason(), now);
                case Step.Pending<DecompositionPlan> pending -> {
                    if (timedOut) {
                        interview.generationFailed(timeout, now);
                    }
                }
            }
        }
        return interviews.saveAndFlush(interview);
    }

    /** Creates the drafts, or records why the plan was refused so generation can be retried. */
    private void applyPlan(Interview interview, DecompositionPlan plan, DiscoverySpecTemplate template,
                           String workflowId, Instant now) {
        try {
            drafts.create(interview, plan, template, workflowId, CurrentUser.username(), now);
            interview.markGenerated(now);
        } catch (IllegalArgumentException e) {
            interview.generationFailed("The generated specs were refused: " + e.getMessage(), now);
        }
    }

    /** A run that cannot be read right now is still pending; the run timeout ends the wait. */
    private static <T> Step<T> resume(java.util.function.Supplier<Step<T>> read) {
        try {
            return read.get();
        } catch (RuntimeException e) {
            log.warn("Discovery assistant run could not be read: {}", e.getMessage());
            return new Step.Pending<>(null);
        }
    }

    private <T> T inTransaction(java.util.function.Supplier<T> work) {
        try {
            return transaction.execute(status -> work.get());
        } catch (OptimisticLockingFailureException e) {
            throw new ControlTowerException(INTERVIEW_BUSY, "The interview was changed at the same time; try again");
        }
    }

    private Interview require(UUID projectId, UUID interviewId) {
        return interviews.findByIdAndProjectId(interviewId, projectId)
                .orElseThrow(() -> new ControlTowerException(INTERVIEW_NOT_FOUND, "Interview not found"));
    }
}
