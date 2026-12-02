package nl.metafactory.aicontrol.controltower.app;

import nl.metafactory.aicontrol.controltower.domain.DiscoverySpecTemplate;
import nl.metafactory.aicontrol.controltower.domain.InterviewQuestion;
import nl.metafactory.aicontrol.controltower.domain.InterviewTemplate;
import nl.metafactory.aicontrol.controltower.domain.SpecContent;
import nl.metafactory.aicontrol.controltower.persistence.DiscoverySpecTemplateRepository;
import nl.metafactory.aicontrol.controltower.persistence.InterviewRepository;
import nl.metafactory.aicontrol.controltower.persistence.InterviewTemplateRepository;
import nl.metafactory.aicontrol.model.DiscoverySpecTemplateDto;
import nl.metafactory.aicontrol.model.DiscoverySpecTemplateRequest;
import nl.metafactory.aicontrol.model.InterviewQuestionDto;
import nl.metafactory.aicontrol.model.InterviewStatus;
import nl.metafactory.aicontrol.model.InterviewTemplateDto;
import nl.metafactory.aicontrol.model.InterviewTemplateRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.SPEC_TEMPLATE_NOT_FOUND;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.TEMPLATE_BUILT_IN;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.TEMPLATE_IN_USE;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.TEMPLATE_NOT_FOUND;
import static nl.metafactory.aicontrol.controltower.app.ControlTowerException.Code.VALIDATION_ERROR;

/** Interview templates (question sets) and spec templates (Markdown formats). Built-in templates are read-only. */
@Service
@Transactional
public class DiscoveryTemplateService {

    /** Interviews that index into their template's questions right now. */
    static final Set<InterviewStatus> IN_PROGRESS = Set.of(InterviewStatus.ACTIVE, InterviewStatus.ASSESSING);

    private final InterviewTemplateRepository templates;
    private final DiscoverySpecTemplateRepository specTemplates;
    private final InterviewRepository interviews;
    private final Clock clock;

    public DiscoveryTemplateService(InterviewTemplateRepository templates, DiscoverySpecTemplateRepository specTemplates,
                                    InterviewRepository interviews, ObjectProvider<Clock> clock) {
        this.templates = templates;
        this.specTemplates = specTemplates;
        this.interviews = interviews;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Transactional(readOnly = true)
    public List<InterviewTemplateDto> listTemplates() {
        return templates.findAllByOrderByNameAsc().stream().map(ControlTowerDtoMapper::toDto).toList();
    }

    public InterviewTemplateDto createTemplate(InterviewTemplateRequest request) {
        InterviewTemplate template = new InterviewTemplate(request.name().strip(), request.kind(),
                questions(request.questions()), false, clock.instant());
        return ControlTowerDtoMapper.toDto(templates.save(template));
    }

    public InterviewTemplateDto updateTemplate(UUID templateId, InterviewTemplateRequest request) {
        InterviewTemplate template = requireTemplate(templateId);
        requireEditable(template);
        List<InterviewQuestion> questions = questions(request.questions());
        if (interviews.existsByTemplateIdAndStatusIn(templateId, IN_PROGRESS)) {
            throw new ControlTowerException(TEMPLATE_IN_USE, "Template is used by an interview in progress");
        }
        template.replace(request.name().strip(), request.kind(), questions, clock.instant());
        return ControlTowerDtoMapper.toDto(template);
    }

    public void deleteTemplate(UUID templateId) {
        InterviewTemplate template = requireTemplate(templateId);
        requireEditable(template);
        if (interviews.existsByTemplateId(templateId)) {
            throw new ControlTowerException(TEMPLATE_IN_USE, "Template is used by interviews");
        }
        templates.delete(template);
    }

    @Transactional(readOnly = true)
    public List<DiscoverySpecTemplateDto> listSpecTemplates() {
        return specTemplates.findAllByOrderByNameAsc().stream().map(ControlTowerDtoMapper::toDto).toList();
    }

    public DiscoverySpecTemplateDto createSpecTemplate(DiscoverySpecTemplateRequest request) {
        if (!request.content().contains(SpecContent.SPEC_ID)
                || !request.content().contains(SpecContent.ACCEPTANCE_CRITERIA)) {
            throw new ControlTowerException(VALIDATION_ERROR, "A spec template needs the placeholders "
                    + SpecContent.SPEC_ID + " and " + SpecContent.ACCEPTANCE_CRITERIA);
        }
        return ControlTowerDtoMapper.toDto(specTemplates.save(new DiscoverySpecTemplate(request.name().strip(),
                request.content(), false, false, clock.instant())));
    }

    /** The given spec template, or the default one when {@code specTemplateId} is null. */
    @Transactional(readOnly = true)
    public DiscoverySpecTemplate requireSpecTemplate(UUID specTemplateId) {
        return (specTemplateId == null ? specTemplates.findFirstByDefaultTemplateTrueOrderByCreatedAtAsc()
                : specTemplates.findById(specTemplateId))
                .orElseThrow(() -> new ControlTowerException(SPEC_TEMPLATE_NOT_FOUND, "Spec template not found"));
    }

    @Transactional(readOnly = true)
    public InterviewTemplate requireTemplate(UUID templateId) {
        return templates.findById(templateId)
                .orElseThrow(() -> new ControlTowerException(TEMPLATE_NOT_FOUND, "Template not found"));
    }

    private static void requireEditable(InterviewTemplate template) {
        if (template.isBuiltIn()) {
            throw new ControlTowerException(TEMPLATE_BUILT_IN, "Built-in templates cannot be changed or deleted");
        }
    }

    private static List<InterviewQuestion> questions(List<InterviewQuestionDto> questions) {
        Set<String> ids = new HashSet<>();
        for (InterviewQuestionDto question : questions) {
            if (!ids.add(question.id().strip())) {
                throw new ControlTowerException(VALIDATION_ERROR, "Question ids must be unique: " + question.id());
            }
        }
        return questions.stream().map(question -> new InterviewQuestion(question.id().strip(),
                question.text().strip(), question.required(), question.maxFollowUps(),
                question.completionCriteria() == null ? null : question.completionCriteria().strip())).toList();
    }
}
