package nl.metafactory.aicontrol.controltower.web;

import nl.metafactory.aicontrol.controltower.app.ControlTowerException;
import nl.metafactory.aicontrol.controltower.app.DiscoveryDispatchService;
import nl.metafactory.aicontrol.controltower.app.DiscoverySpecService;
import nl.metafactory.aicontrol.controltower.app.DiscoveryTemplateService;
import nl.metafactory.aicontrol.controltower.app.InterviewService;
import nl.metafactory.aicontrol.generated.api.ControlTowerApi;
import nl.metafactory.aicontrol.model.ApiErrorResponse;
import nl.metafactory.aicontrol.model.DiscoveryDispatchRequest;
import nl.metafactory.aicontrol.model.DiscoveryGraphDto;
import nl.metafactory.aicontrol.model.DiscoverySpecDto;
import nl.metafactory.aicontrol.model.DiscoverySpecGenerationRequest;
import nl.metafactory.aicontrol.model.DiscoverySpecTemplateDto;
import nl.metafactory.aicontrol.model.DiscoverySpecTemplateRequest;
import nl.metafactory.aicontrol.model.DispatchOutcomeDto;
import nl.metafactory.aicontrol.model.DispatchProposalItemDto;
import nl.metafactory.aicontrol.model.InterviewAnswerRequest;
import nl.metafactory.aicontrol.model.InterviewDto;
import nl.metafactory.aicontrol.model.InterviewStartRequest;
import nl.metafactory.aicontrol.model.InterviewTemplateDto;
import nl.metafactory.aicontrol.model.InterviewTemplateRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * ControlTower: interview-first discovery that turns interviews into small, dependency-aware specs. Thin controller;
 * exception handlers are controller-local so access denial still reaches Spring Security (403) and unexpected
 * failures stay 500.
 */
@RestController
public class ControlTowerController implements ControlTowerApi {

    private static final int MAX_MESSAGE_LENGTH = 500;

    private final DiscoveryTemplateService templates;
    private final InterviewService interviews;
    private final DiscoverySpecService specs;
    private final DiscoveryDispatchService dispatch;

    public ControlTowerController(DiscoveryTemplateService templates, InterviewService interviews,
                                  DiscoverySpecService specs, DiscoveryDispatchService dispatch) {
        this.templates = templates;
        this.interviews = interviews;
        this.specs = specs;
        this.dispatch = dispatch;
    }

    @Override
    public ResponseEntity<List<InterviewTemplateDto>> listInterviewTemplates() {
        return ResponseEntity.ok(templates.listTemplates());
    }

    @Override
    public ResponseEntity<InterviewTemplateDto> createInterviewTemplate(InterviewTemplateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(templates.createTemplate(request));
    }

    @Override
    public ResponseEntity<InterviewTemplateDto> updateInterviewTemplate(UUID templateId,
                                                                        InterviewTemplateRequest request) {
        return ResponseEntity.ok(templates.updateTemplate(templateId, request));
    }

    @Override
    public ResponseEntity<Void> deleteInterviewTemplate(UUID templateId) {
        templates.deleteTemplate(templateId);
        return ResponseEntity.noContent().build();
    }

    @Override
    public ResponseEntity<List<DiscoverySpecTemplateDto>> listDiscoverySpecTemplates() {
        return ResponseEntity.ok(templates.listSpecTemplates());
    }

    @Override
    public ResponseEntity<DiscoverySpecTemplateDto> createDiscoverySpecTemplate(DiscoverySpecTemplateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(templates.createSpecTemplate(request));
    }

    @Override
    public ResponseEntity<List<InterviewDto>> listInterviews(UUID projectId) {
        return ResponseEntity.ok(interviews.list(projectId));
    }

    @Override
    public ResponseEntity<InterviewDto> startInterview(UUID projectId, InterviewStartRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(interviews.start(projectId, request));
    }

    @Override
    public ResponseEntity<InterviewDto> getInterview(UUID projectId, UUID interviewId) {
        return ResponseEntity.ok(interviews.get(projectId, interviewId));
    }

    @Override
    public ResponseEntity<InterviewDto> answerInterview(UUID projectId, UUID interviewId,
                                                        InterviewAnswerRequest request) {
        return ResponseEntity.ok(interviews.answer(projectId, interviewId, request.answer()));
    }

    @Override
    public ResponseEntity<InterviewDto> generateDiscoverySpecs(UUID projectId, UUID interviewId,
                                                               DiscoverySpecGenerationRequest request) {
        return ResponseEntity.ok(interviews.generate(projectId, interviewId, request));
    }

    @Override
    public ResponseEntity<List<DiscoverySpecDto>> listDiscoverySpecs(UUID projectId) {
        return ResponseEntity.ok(specs.list(projectId));
    }

    @Override
    public ResponseEntity<DiscoverySpecDto> approveDiscoverySpec(UUID projectId, UUID specId) {
        return ResponseEntity.ok(specs.approve(projectId, specId));
    }

    @Override
    public ResponseEntity<DiscoveryGraphDto> getDiscoveryGraph(UUID projectId) {
        return ResponseEntity.ok(specs.graph(projectId));
    }

    @Override
    public ResponseEntity<List<DispatchProposalItemDto>> getDispatchProposal(UUID projectId) {
        return ResponseEntity.ok(dispatch.proposal(projectId));
    }

    @Override
    public ResponseEntity<List<DispatchOutcomeDto>> dispatchDiscoverySpecs(UUID projectId,
                                                                           DiscoveryDispatchRequest request) {
        return ResponseEntity.ok(dispatch.dispatch(projectId, request.workflowId().strip()));
    }

    @ExceptionHandler(ControlTowerException.class)
    public ResponseEntity<ApiErrorResponse> handleControlTowerException(ControlTowerException e) {
        return ResponseEntity.status(e.getHttpStatus()).body(new ApiErrorResponse(e.getCode().name(),
                e.getMessage() == null || e.getMessage().isBlank() ? e.getCode().name() : e.getMessage()));
    }

    /** Field names and messages only; rejected values are never echoed. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException e) {
        List<String> parts = new ArrayList<>();
        for (FieldError fieldError : e.getBindingResult().getFieldErrors()) {
            parts.add(fieldError.getField() + ": " + fieldError.getDefaultMessage());
        }
        String message = "Request validation failed: " + String.join("; ", parts);
        return validationError(message.length() > MAX_MESSAGE_LENGTH
                ? message.substring(0, MAX_MESSAGE_LENGTH) : message);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiErrorResponse> handleUnreadableBody(HttpMessageNotReadableException e) {
        return validationError("Request body is missing or malformed");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return validationError("Path parameter " + e.getName() + " has an invalid format");
    }

    private static ResponseEntity<ApiErrorResponse> validationError(String message) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(
                new ApiErrorResponse(ControlTowerException.Code.VALIDATION_ERROR.name(), message));
    }
}
