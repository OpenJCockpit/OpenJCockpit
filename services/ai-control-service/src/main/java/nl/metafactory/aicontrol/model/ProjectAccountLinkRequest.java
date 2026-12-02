package nl.metafactory.aicontrol.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ProjectAccountLinkRequest(
        @NotBlank @Size(max = 255) @Pattern(regexp = "\\s*\\S+\\s*", message = "must not contain whitespace")
        String accountId,
        @Size(max = 255) String displayName
) {}
