package nl.metafactory.aicontrol.controltower.domain;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Renders a spec template and inspects spec text. Only whitelisted placeholders are substituted. The policy
 * engine never receives spec text: the facts it needs (acceptance criteria, secrets) are derived here.
 */
public final class SpecContent {

    public static final String SPEC_ID = "{{SPEC_ID}}";
    public static final String ACCEPTANCE_CRITERIA = "{{ACCEPTANCE_CRITERIA}}";

    private static final Pattern CRITERION = Pattern.compile("(?m)^\\s*[-*] \\[[ xX]] (.+)$");

    /** Private keys and access tokens that must never be pushed to Git. */
    private static final List<Pattern> SECRETS = List.of(
            Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----"),
            Pattern.compile("AKIA[0-9A-Z]{16}"),
            Pattern.compile("gh[pousr]_[A-Za-z0-9]{36,}"),
            Pattern.compile("glpat-[A-Za-z0-9_-]{20,}"),
            Pattern.compile("xox[abprs]-[A-Za-z0-9-]{10,}"));

    private SpecContent() {
    }

    public static String render(String template, UUID specId, String workflowId, String title, String summary,
                                List<UUID> dependencies, List<String> acceptanceCriteria) {
        String criteria = String.join("\n", acceptanceCriteria.stream()
                .map(criterion -> "- [ ] " + oneLine(criterion)).toList());
        return template.replace(SPEC_ID, specId.toString())
                .replace("{{WORKFLOW_ID}}", workflowId)
                .replace("{{TITLE}}", oneLine(title))
                .replace("{{SUMMARY}}", summary.strip())
                .replace("{{DEPENDENCIES}}", dependencies.toString())
                .replace(ACCEPTANCE_CRITERIA, criteria);
    }

    /** The {@code - [ ] ...} checklist items of a spec. */
    public static int acceptanceCriteriaCount(String body) {
        return (int) CRITERION.matcher(body).results().count();
    }

    public static boolean containsSecret(String body) {
        return SECRETS.stream().anyMatch(pattern -> pattern.matcher(body).find());
    }

    private static String oneLine(String value) {
        return value.replace('\n', ' ').strip();
    }
}
