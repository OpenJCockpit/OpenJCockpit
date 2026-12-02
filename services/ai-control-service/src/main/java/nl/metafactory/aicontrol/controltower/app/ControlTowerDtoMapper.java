package nl.metafactory.aicontrol.controltower.app;

import nl.metafactory.aicontrol.controltower.domain.DependencyGraph;
import nl.metafactory.aicontrol.controltower.domain.DiscoverySpec;
import nl.metafactory.aicontrol.controltower.domain.DiscoverySpecTemplate;
import nl.metafactory.aicontrol.controltower.domain.Interview;
import nl.metafactory.aicontrol.controltower.domain.InterviewTemplate;
import nl.metafactory.aicontrol.model.DiscoveryGraphDto;
import nl.metafactory.aicontrol.model.DiscoveryGraphNodeDto;
import nl.metafactory.aicontrol.model.DiscoverySpecDto;
import nl.metafactory.aicontrol.model.DiscoverySpecTemplateDto;
import nl.metafactory.aicontrol.model.InterviewAnswerDto;
import nl.metafactory.aicontrol.model.InterviewDto;
import nl.metafactory.aicontrol.model.InterviewQuestionDto;
import nl.metafactory.aicontrol.model.InterviewTemplateDto;

/** Entity to API record mapping for ControlTower. */
public final class ControlTowerDtoMapper {

    private ControlTowerDtoMapper() {
    }

    public static InterviewTemplateDto toDto(InterviewTemplate template) {
        return new InterviewTemplateDto(template.getId(), template.getName(), template.getKind(),
                template.getQuestions().stream().map(question -> new InterviewQuestionDto(question.id(),
                        question.text(), question.required(), question.maxFollowUps(),
                        question.completionCriteria())).toList(),
                template.isBuiltIn());
    }

    public static DiscoverySpecTemplateDto toDto(DiscoverySpecTemplate template) {
        return new DiscoverySpecTemplateDto(template.getId(), template.getName(), template.getContent(),
                template.isDefaultTemplate(), template.isBuiltIn());
    }

    public static InterviewDto toDto(Interview interview) {
        return new InterviewDto(interview.getId(), interview.getProjectId(), interview.getTemplateId(),
                interview.getKind(), interview.getTitle(), interview.getStatus(),
                interview.getAnswers().stream().map(answer -> new InterviewAnswerDto(answer.questionId(),
                        answer.question(), answer.answer())).toList(),
                interview.getQuestionIndex(), interview.getFollowUps(), interview.getCurrentQuestion(),
                interview.getAssistantMessage(), interview.getCreatedBy(), interview.getCreatedAt(),
                interview.getUpdatedAt());
    }

    public static DiscoverySpecDto toDto(DiscoverySpec spec) {
        return new DiscoverySpecDto(spec.getId(), spec.getProjectId(), spec.getInterviewId(), spec.getOrdinal(),
                spec.getTitle(),
                spec.getSlug(), spec.getStatus(), spec.getBody(), spec.getDependsOn(), spec.getSpecFile(),
                spec.getBranch(), spec.getCommitHash(), spec.getPullRequestUrl(), spec.getQueueItemId(),
                spec.getCreatedBy(), spec.getApprovedBy(), spec.getApprovedAt(), spec.getDispatchedBy(),
                spec.getDispatchedAt(), spec.getCreatedAt());
    }

    public static DiscoveryGraphDto toDto(DependencyGraph.Graph graph) {
        return new DiscoveryGraphDto(graph.nodes().stream().map(node -> new DiscoveryGraphNodeDto(node.id(),
                node.title(), node.status(), node.dependsOn(), node.ready())).toList(), graph.topologicalOrder());
    }
}
