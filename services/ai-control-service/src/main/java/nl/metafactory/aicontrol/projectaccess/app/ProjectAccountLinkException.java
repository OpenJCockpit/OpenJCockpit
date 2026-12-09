package nl.metafactory.aicontrol.projectaccess.app;

public class ProjectAccountLinkException extends RuntimeException {

    public enum Code { PROJECT_NOT_FOUND, LINK_NOT_FOUND, ACCOUNT_ALREADY_LINKED }

    private final Code code;

    public ProjectAccountLinkException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public Code getCode() {
        return code;
    }
}
