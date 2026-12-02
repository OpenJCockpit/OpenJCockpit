package nl.metafactory.aicontrol.controltower.app;

import org.springframework.http.HttpStatus;

/** A refused ControlTower request: a fixed code (mapped to its HTTP status) and a message for the dashboard. */
public class ControlTowerException extends RuntimeException {

    public enum Code {
        VALIDATION_ERROR(HttpStatus.BAD_REQUEST),
        TEMPLATE_KIND_MISMATCH(HttpStatus.BAD_REQUEST),
        PROJECT_INTERVIEW_REQUIRED(HttpStatus.BAD_REQUEST),

        POLICY_DENIED(HttpStatus.FORBIDDEN),

        PROJECT_NOT_FOUND(HttpStatus.NOT_FOUND),
        TEMPLATE_NOT_FOUND(HttpStatus.NOT_FOUND),
        SPEC_TEMPLATE_NOT_FOUND(HttpStatus.NOT_FOUND),
        INTERVIEW_NOT_FOUND(HttpStatus.NOT_FOUND),
        SPEC_NOT_FOUND(HttpStatus.NOT_FOUND),

        TEMPLATE_BUILT_IN(HttpStatus.CONFLICT),
        TEMPLATE_IN_USE(HttpStatus.CONFLICT),
        INTERVIEW_NOT_ACTIVE(HttpStatus.CONFLICT),
        INTERVIEW_NOT_COMPLETE(HttpStatus.CONFLICT),
        INTERVIEW_BUSY(HttpStatus.CONFLICT),
        SPEC_NOT_DRAFT(HttpStatus.CONFLICT),
        PROJECT_INACTIVE(HttpStatus.CONFLICT),
        GIT_URL_MISSING(HttpStatus.CONFLICT),
        GIT_AUTH_FAILED(HttpStatus.CONFLICT),
        BRANCH_EXISTS(HttpStatus.CONFLICT),
        INVALID_DEPENDENCIES(HttpStatus.CONFLICT),

        GIT_PUBLICATION_FAILED(HttpStatus.BAD_GATEWAY),
        EMBABEL_UNAVAILABLE(HttpStatus.BAD_GATEWAY);

        private final HttpStatus status;

        Code(HttpStatus status) {
            this.status = status;
        }

        public HttpStatus httpStatus() {
            return status;
        }
    }

    private final Code code;

    public ControlTowerException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public ControlTowerException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code getCode() {
        return code;
    }

    public HttpStatus getHttpStatus() {
        return code.httpStatus();
    }
}
