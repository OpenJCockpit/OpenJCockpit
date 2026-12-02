package nl.metafactory.aicontrol.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * ControlTower (interview-first discovery) settings. Every default is also a field initialiser so a truncated or
 * absent YAML block cannot silently change behaviour.
 */
@Validated
@ConfigurationProperties(prefix = "openjcockpit.controltower")
public class ControlTowerProperties {

    /** The workflow written into generated specs when the generation request names none. */
    @NotBlank
    private String defaultWorkflowId = "wf-spec-implement";

    /** Upper bound of specs one generation may produce: specs must stay small. */
    @Min(1) @Max(20)
    private int maxSpecsPerGeneration = 6;

    @Valid
    @NotNull
    private Assistant assistant = new Assistant();

    @Valid
    @NotNull
    private Ranking ranking = new Ranking();

    public String getDefaultWorkflowId() { return defaultWorkflowId; }
    public void setDefaultWorkflowId(String defaultWorkflowId) { this.defaultWorkflowId = defaultWorkflowId; }
    public int getMaxSpecsPerGeneration() { return maxSpecsPerGeneration; }
    public void setMaxSpecsPerGeneration(int maxSpecsPerGeneration) { this.maxSpecsPerGeneration = maxSpecsPerGeneration; }
    public Assistant getAssistant() { return assistant; }
    public void setAssistant(Assistant assistant) { this.assistant = assistant; }
    public Ranking getRanking() { return ranking; }
    public void setRanking(Ranking ranking) { this.ranking = ranking; }

    /** Who assesses answers and decomposes interviews into specs. */
    public enum AssistantMode {
        /** Agent workflows run by embabel-agent-service (the agents in agents/controltower). */
        EMBABEL,
        /** Deterministic demonstration: no LLM, illustrative specs only. */
        DEMO
    }

    public static class Assistant {
        @NotNull
        private AssistantMode mode = AssistantMode.EMBABEL;
        @NotBlank
        private String assessWorkflowId = "wf-discovery-assess";
        @NotBlank
        private String decomposeWorkflowId = "wf-discovery-decompose";
        /** A pending assistant run whose result has not arrived after this long is given up. */
        @NotNull @DurationMin(seconds = 1)
        private Duration runTimeout = Duration.ofMinutes(30);

        public AssistantMode getMode() { return mode; }
        public void setMode(AssistantMode mode) { this.mode = mode; }
        public String getAssessWorkflowId() { return assessWorkflowId; }
        public void setAssessWorkflowId(String assessWorkflowId) { this.assessWorkflowId = assessWorkflowId; }
        public String getDecomposeWorkflowId() { return decomposeWorkflowId; }
        public void setDecomposeWorkflowId(String decomposeWorkflowId) { this.decomposeWorkflowId = decomposeWorkflowId; }
        public Duration getRunTimeout() { return runTimeout; }
        public void setRunTimeout(Duration runTimeout) { this.runTimeout = runTimeout; }
    }

    /** Ranks ready specs for dispatch; it can never bypass a dependency. */
    public enum RankingProvider {
        DETERMINISTIC,
        LAYA,
        JEV
    }

    public static class Ranking {
        @NotNull
        private RankingProvider provider = RankingProvider.DETERMINISTIC;
        @NotBlank
        private String endpoint = "https://api.laya.studio/v1/systemone";
        /** Required for LAYA and JEV; never logged. */
        private String apiKey = "";
        @NotNull @DurationMin(millis = 100)
        private Duration connectTimeout = Duration.ofSeconds(5);
        @NotNull @DurationMin(millis = 100)
        private Duration readTimeout = Duration.ofSeconds(30);

        public RankingProvider getProvider() { return provider; }
        public void setProvider(RankingProvider provider) { this.provider = provider; }
        public String getEndpoint() { return endpoint; }
        public void setEndpoint(String endpoint) { this.endpoint = endpoint; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public Duration getConnectTimeout() { return connectTimeout; }
        public void setConnectTimeout(Duration connectTimeout) { this.connectTimeout = connectTimeout; }
        public Duration getReadTimeout() { return readTimeout; }
        public void setReadTimeout(Duration readTimeout) { this.readTimeout = readTimeout; }
    }
}
