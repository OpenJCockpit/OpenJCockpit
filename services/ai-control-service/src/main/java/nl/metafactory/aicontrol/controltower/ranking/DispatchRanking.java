package nl.metafactory.aicontrol.controltower.ranking;

import nl.metafactory.aicontrol.config.ControlTowerProperties;
import nl.metafactory.aicontrol.config.ControlTowerProperties.RankingProvider;
import nl.metafactory.aicontrol.controltower.domain.DiscoverySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.util.Map;

/**
 * Ranks ready specs for dispatch: deterministically, or by asking the Laya/Jev decision API ({@code /v1/systemone})
 * for an urgency. Ranking only orders specs whose dependencies are done; it can never bypass a dependency. The
 * external API receives the spec's title and at most {@value #MAX_SUMMARY} characters of its text: opt in only after
 * a data classification and vendor review. Any failure falls back to the deterministic rank.
 */
@Component
public class DispatchRanking {

    public record Rank(int score, String reason) {
    }

    static final int DEFAULT_SCORE = 50;
    static final int MAX_SUMMARY = 1200;
    static final double MIN_CONFIDENCE = 0.75;

    private final ControlTowerProperties.Ranking settings;
    private final RestClient rest;

    @Autowired
    public DispatchRanking(ControlTowerProperties properties) {
        this(properties, restClient(properties.getRanking()));
    }

    DispatchRanking(ControlTowerProperties properties, RestClient rest) {
        this.settings = properties.getRanking();
        this.rest = rest;
    }

    private static RestClient restClient(ControlTowerProperties.Ranking settings) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(settings.getConnectTimeout());
        factory.setReadTimeout(settings.getReadTimeout());
        return RestClient.builder().requestFactory(factory).build();
    }

    public Rank rank(DiscoverySpec spec) {
        RankingProvider provider = settings.getProvider();
        if (provider == RankingProvider.DETERMINISTIC) {
            return new Rank(DEFAULT_SCORE, "Deterministic default");
        }
        if (settings.getApiKey() == null || settings.getApiKey().isBlank()) {
            return new Rank(DEFAULT_SCORE, provider + " has no API key: deterministic fallback");
        }
        try {
            String body = spec.getBody();
            Map<String, Object> request = Map.of(
                    "state", Map.of("title", spec.getTitle(),
                            "summary", body.substring(0, Math.min(MAX_SUMMARY, body.length()))),
                    "questions", Map.of("priority", Map.of("type", "choice",
                            "instructions", "Select urgency based on security or direct business impact; "
                                    + "prefer normal when unclear",
                            "criteria", Map.of("urgent", "Confirmed security or production blocker",
                                    "high", "High immediate impact", "normal", "Ordinary planned development"))));
            JsonNode response = rest.post().uri(settings.getEndpoint())
                    .headers(headers -> headers.setBearerAuth(settings.getApiKey()))
                    .contentType(MediaType.APPLICATION_JSON).body(request).retrieve().body(JsonNode.class);
            if (response == null) {
                return new Rank(DEFAULT_SCORE, "Decision service returned an empty response");
            }
            JsonNode answer = response.path("answers").path("priority");
            double confidence = answer.path("confidence").asDouble(0);
            if (confidence < MIN_CONFIDENCE) {
                return new Rank(DEFAULT_SCORE, "Low confidence fallback");
            }
            int score = switch (answer.path("choice").asString("")) {
                case "urgent" -> 90;
                case "high" -> 70;
                default -> DEFAULT_SCORE;
            };
            return new Rank(score, provider + " confidence=" + confidence);
        } catch (RuntimeException e) {
            return new Rank(DEFAULT_SCORE, "Decision service unavailable: deterministic fallback");
        }
    }
}
