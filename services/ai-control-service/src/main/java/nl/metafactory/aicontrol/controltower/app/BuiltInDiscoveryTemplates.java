package nl.metafactory.aicontrol.controltower.app;

import nl.metafactory.aicontrol.controltower.domain.DiscoverySpecTemplate;
import nl.metafactory.aicontrol.controltower.domain.InterviewQuestion;
import nl.metafactory.aicontrol.controltower.domain.InterviewTemplate;
import nl.metafactory.aicontrol.controltower.persistence.DiscoverySpecTemplateRepository;
import nl.metafactory.aicontrol.controltower.persistence.InterviewTemplateRepository;
import nl.metafactory.aicontrol.model.InterviewKind;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Seeds the built-in (read-only) project and feature interview templates and the default spec template on an
 * empty installation. Existing templates are never touched.
 */
@Component
public class BuiltInDiscoveryTemplates implements ApplicationRunner {

    static final String SPEC_TEMPLATE_RESOURCE = "controltower/spec-template.md";

    private final InterviewTemplateRepository templates;
    private final DiscoverySpecTemplateRepository specTemplates;
    private final Clock clock;

    public BuiltInDiscoveryTemplates(InterviewTemplateRepository templates,
                                     DiscoverySpecTemplateRepository specTemplates, ObjectProvider<Clock> clock) {
        this.templates = templates;
        this.specTemplates = specTemplates;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Instant now = clock.instant();
        if (specTemplates.count() == 0) {
            specTemplates.save(new DiscoverySpecTemplate("OpenJCockpit default", read(SPEC_TEMPLATE_RESOURCE),
                    true, true, now));
        }
        if (templates.count() > 0) {
            return;
        }
        templates.save(new InterviewTemplate("Project discovery", InterviewKind.PROJECT, List.of(
                new InterviewQuestion("goal", "What is the measurable project outcome and who benefits?", true, 2,
                        "User groups and measurable objective"),
                new InterviewQuestion("scope", "What is included and explicitly out of scope?", true, 2,
                        "Inclusions and non-goals"),
                new InterviewQuestion("architecture",
                        "Which architecture, integrations, technologies and constraints apply?", true, 2,
                        "Technical boundaries are concrete"),
                new InterviewQuestion("quality", "Which ISO 25010, security and acceptance requirements are important?",
                        true, 2, "Verifiable quality requirements")), true, now));
        templates.save(new InterviewTemplate("Feature discovery", InterviewKind.FEATURE, List.of(
                new InterviewQuestion("goal", "Who needs this feature and which problem does it solve?", true, 2,
                        "Identified user and value"),
                new InterviewQuestion("behavior", "What should happen in the happy path and relevant failures?", true,
                        2, "Concrete examples and error paths"),
                new InterviewQuestion("acceptance", "Which testable criteria determine that this feature is done?",
                        true, 2, "Measurable acceptance criteria"),
                new InterviewQuestion("non-goals", "What must explicitly not change?", true, 2,
                        "Boundaries and backward compatibility")), true, now));
    }

    static String read(String resource) {
        try (InputStream input = new ClassPathResource(resource).getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Built-in spec template " + resource + " is missing", e);
        }
    }
}
