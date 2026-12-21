package nl.metafactory.aicontrol.service;

import nl.metafactory.aicontrol.client.WorkflowStartInputDto;
import nl.metafactory.aicontrol.model.GitCredentialType;
import nl.metafactory.aicontrol.model.Project;
import nl.metafactory.aicontrol.model.ProjectGitCredential;
import nl.metafactory.aicontrol.repository.ProjectGitCredentialRepository;
import nl.metafactory.aicontrol.repository.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

/**
 * Enriches the workflow start input with project data before it is sent to the
 * embabel-agent-service: the project's repository URL (if the client did not
 * provide one) and the project's active git credentials (decrypted),
 * kept so the workflow can run where the repository is cloned (the built-in
 * git publication of the agent service was removed). Secrets only leave the
 * ai-control-service towards the agent service — never towards the
 * browser.
 */
@Service
public class WorkflowStartEnrichmentService {

    private static final Logger log = LoggerFactory.getLogger(WorkflowStartEnrichmentService.class);

    private final ProjectRepository projectRepository;
    private final ProjectGitCredentialRepository credentialRepository;
    private final CredentialEncryptionService encryption;
    private final SpecContentSource specContents;

    /** Reads the content of a spec of a project's repository ({@code specs/} folder) by its file name. */
    @FunctionalInterface
    public interface SpecContentSource {
        Optional<String> read(UUID projectId, String fileName);
    }

    WorkflowStartEnrichmentService(ProjectRepository projectRepository,
                                   ProjectGitCredentialRepository credentialRepository,
                                   CredentialEncryptionService encryption) {
        this(projectRepository, credentialRepository, encryption, (projectId, fileName) -> Optional.empty());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public WorkflowStartEnrichmentService(ProjectRepository projectRepository,
                                          ProjectGitCredentialRepository credentialRepository,
                                          CredentialEncryptionService encryption,
                                          ProjectSpecService projectSpecs) {
        this(projectRepository, credentialRepository, encryption, projectSpecs::readSpecContent);
    }

    WorkflowStartEnrichmentService(ProjectRepository projectRepository,
                                   ProjectGitCredentialRepository credentialRepository,
                                   CredentialEncryptionService encryption,
                                   SpecContentSource specContents) {
        this.projectRepository = projectRepository;
        this.credentialRepository = credentialRepository;
        this.encryption = encryption;
        this.specContents = specContents;
    }

    public WorkflowStartInputDto enrich(WorkflowStartInputDto input) {
        UUID projectId = parseProjectId(input.projectId());
        if (projectId == null) {
            return input;
        }

        // Q1 (MADP-54): the project always wins for baseBranch, exactly as it already does for
        // credentials — so the project is loaded unconditionally, with exactly one findById per start.
        Optional<Project> project = projectRepository.findById(projectId);

        String repositoryUrl = input.repositoryUrl();
        if (repositoryUrl == null || repositoryUrl.isBlank()) {
            repositoryUrl = project.map(Project::getGitUrl).orElse(repositoryUrl);
        }

        // A caller-supplied baseBranch only survives when no project context is available; when the
        // project resolves it is overwritten with the project's defaultBranch — including to null
        // when that branch is blank (Q1 read literally; see 04-release-note.md).
        String baseBranch = trimToNull(input.baseBranch());
        if (project.isPresent()) {
            baseBranch = trimToNull(project.get().getDefaultBranch());
        }

        String username = input.gitUsername();
        String token = input.gitToken();
        ProjectGitCredential credential = credentialRepository
                .findFirstByProjectIdAndActiveOrderByCreatedAtDesc(projectId, (short) 1)
                .orElse(null);
        if (credential != null && credential.getCredentialType() != GitCredentialType.NONE) {
            username = credential.getUsername() != null ? credential.getUsername() : "token";
            token = credential.getEncryptedSecret() != null
                    ? encryption.decrypt(credential.getEncryptedSecret()) : "";
        }

        boolean specIsTheInput = input.prompt() == null || input.prompt().isBlank();
        return new WorkflowStartInputDto(input.prompt(), specPayload(projectId, input.specFile(), specIsTheInput),
                repositoryUrl, input.projectId(), username, token, baseBranch);
    }

    /**
     * The spec of a start could not be resolved to its content. {@link #notFound()} is final (the name is not
     * a spec on the project's base branch); otherwise reading failed and a later attempt may succeed.
     */
    public static final class SpecUnavailableException extends ResponseStatusException {
        private final boolean notFound;

        public SpecUnavailableException(boolean notFound, String reason, Throwable cause) {
            // 422 by code: its HttpStatus constant was renamed in Spring Framework 7.
            super(notFound ? HttpStatusCode.valueOf(422) : HttpStatus.SERVICE_UNAVAILABLE, reason, cause);
            this.notFound = notFound;
        }

        public boolean notFound() {
            return notFound;
        }
    }

    /**
     * The dashboard and the spec queue send the selected spec's file name. The agents get the spec itself as
     * their input, read here from the project repository's {@code specs/} folder, so they need neither a git
     * clone nor git tools to know what to work on.
     *
     * <p>When the spec is the run's only input (no prompt), a name that cannot be resolved stops the start
     * ({@link SpecUnavailableException}): passing the bare name on would have the agents work without the
     * spec and invent one. With a prompt, the prompt is the input and the name is passed on unchanged.
     */
    String specPayload(UUID projectId, String specFile, boolean specIsTheInput) {
        if (specFile == null || specFile.isBlank() || specFile.contains("\n")) {
            return specFile;
        }
        String name = specFile.trim();
        Optional<String> content;
        try {
            content = specContents.read(projectId, name);
        } catch (RuntimeException e) {
            log.warn("Spec {} of project {} could not be read ({})", name, projectId, e.getClass().getSimpleName());
            if (specIsTheInput) {
                throw new SpecUnavailableException(false, "Spec specs/" + name + " could not be read from the "
                        + "project repository; try again later", e);
            }
            return specFile;
        }
        if (content.isPresent()) {
            return "# Spec: specs/" + name + "\n\n" + content.get();
        }
        log.warn("Selected spec {} not found in the specs folder of project {}", name, projectId);
        if (specIsTheInput) {
            throw new SpecUnavailableException(true, "Spec specs/" + name + " was not found on the project's base "
                    + "branch; merge its branch first", null);
        }
        return specFile;
    }

    private static String trimToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private UUID parseProjectId(String projectId) {
        if (projectId == null || projectId.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(projectId);
        } catch (IllegalArgumentException e) {
            log.warn("Invalid project id at workflow start: {}", projectId);
            return null;
        }
    }
}
