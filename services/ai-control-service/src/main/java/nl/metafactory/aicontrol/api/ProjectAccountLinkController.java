package nl.metafactory.aicontrol.api;

import nl.metafactory.aicontrol.generated.api.ProjectAccountLinkApi;
import nl.metafactory.aicontrol.model.ApiErrorResponse;
import nl.metafactory.aicontrol.model.ProjectAccountLinkDto;
import nl.metafactory.aicontrol.model.ProjectAccountLinkRequest;
import nl.metafactory.aicontrol.projectaccess.app.ProjectAccountLinkException;
import nl.metafactory.aicontrol.projectaccess.app.ProjectAccountLinkService;
import nl.metafactory.common.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Admin-only management of the IAM accounts linked to a project; the role is enforced in config/SecurityConfig. */
@RestController
public class ProjectAccountLinkController implements ProjectAccountLinkApi {

    private final ProjectAccountLinkService service;

    public ProjectAccountLinkController(ProjectAccountLinkService service) {
        this.service = service;
    }

    @Override
    public ResponseEntity<List<ProjectAccountLinkDto>> listProjectAccountLinks(UUID id) {
        return ResponseEntity.ok(service.list(id));
    }

    @Override
    public ResponseEntity<ProjectAccountLinkDto> assignProjectAccount(UUID id, ProjectAccountLinkRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.assign(id, request, CurrentUser.username()));
    }

    @Override
    public ResponseEntity<Void> revokeProjectAccount(UUID id, String accountId) {
        service.revoke(id, accountId, CurrentUser.username());
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(ProjectAccountLinkException.class)
    public ResponseEntity<ApiErrorResponse> handleProjectAccountLinkException(ProjectAccountLinkException e) {
        HttpStatus status = switch (e.getCode()) {
            case PROJECT_NOT_FOUND, LINK_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case ACCOUNT_ALREADY_LINKED -> HttpStatus.CONFLICT;
        };
        return ResponseEntity.status(status).body(new ApiErrorResponse(e.getCode().name(), e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidationException(MethodArgumentNotValidException e) {
        FieldError fieldError = e.getBindingResult().getFieldError();
        String message = fieldError != null
                ? fieldError.getField() + ": " + fieldError.getDefaultMessage()
                : "Validation failed";
        return ResponseEntity.badRequest().body(new ApiErrorResponse("VALIDATION_ERROR", message));
    }
}
