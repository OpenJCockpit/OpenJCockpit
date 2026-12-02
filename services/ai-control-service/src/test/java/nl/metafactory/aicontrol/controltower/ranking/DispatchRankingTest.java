package nl.metafactory.aicontrol.controltower.ranking;

import nl.metafactory.aicontrol.config.ControlTowerProperties;
import nl.metafactory.aicontrol.config.ControlTowerProperties.RankingProvider;
import nl.metafactory.aicontrol.controltower.domain.DiscoverySpec;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DispatchRankingTest {

    private MockWebServer server;
    private ControlTowerProperties properties;
    private final DiscoverySpec spec = new DiscoverySpec(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1,
            "Fix login", "fix-login", "b".repeat(2000), List.of(), "alice", Instant.now());

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        properties = new ControlTowerProperties();
        properties.getRanking().setProvider(RankingProvider.LAYA);
        properties.getRanking().setEndpoint(server.url("/v1/systemone").toString());
        properties.getRanking().setApiKey("key-1");
        properties.getRanking().setReadTimeout(Duration.ofSeconds(2));
    }

    @AfterEach
    void tearDown() throws IOException {
        server.shutdown();
    }

    private DispatchRanking.Rank rankWithAnswer(String body) {
        server.enqueue(new MockResponse().setBody(body).addHeader("Content-Type", "application/json"));
        return new DispatchRanking(properties).rank(spec);
    }

    @Test
    void deterministicRankingCallsNothing() {
        properties.getRanking().setProvider(RankingProvider.DETERMINISTIC);
        assertThat(new DispatchRanking(properties).rank(spec))
                .isEqualTo(new DispatchRanking.Rank(50, "Deterministic default"));
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void externalProviderWithoutKeyFallsBack() {
        properties.getRanking().setApiKey(" ");
        assertThat(new DispatchRanking(properties).rank(spec).reason()).contains("has no API key");
        properties.getRanking().setApiKey(null);
        assertThat(new DispatchRanking(properties).rank(spec).score()).isEqualTo(50);
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void confidentChoicesMapToScoresAndTheRequestIsBounded() throws Exception {
        assertThat(rankWithAnswer("{\"answers\":{\"priority\":{\"choice\":\"urgent\",\"confidence\":0.9}}}"))
                .isEqualTo(new DispatchRanking.Rank(90, "LAYA confidence=0.9"));
        var request = server.takeRequest();
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer key-1");
        String body = request.getBody().readUtf8();
        assertThat(body).contains("\"title\":\"Fix login\"").contains("b".repeat(DispatchRanking.MAX_SUMMARY))
                .doesNotContain("b".repeat(DispatchRanking.MAX_SUMMARY + 1));

        assertThat(rankWithAnswer("{\"answers\":{\"priority\":{\"choice\":\"high\",\"confidence\":0.8}}}").score())
                .isEqualTo(70);
        assertThat(rankWithAnswer("{\"answers\":{\"priority\":{\"choice\":\"normal\",\"confidence\":1}}}").score())
                .isEqualTo(50);
    }

    @Test
    void lowConfidenceEmptyOrFailingAnswersFallBack() {
        assertThat(rankWithAnswer("{\"answers\":{\"priority\":{\"choice\":\"urgent\",\"confidence\":0.5}}}"))
                .isEqualTo(new DispatchRanking.Rank(50, "Low confidence fallback"));
        assertThat(rankWithAnswer("{}").reason()).isEqualTo("Low confidence fallback");
        server.enqueue(new MockResponse().setResponseCode(204));
        assertThat(new DispatchRanking(properties).rank(spec).reason())
                .isEqualTo("Decision service returned an empty response");
        server.enqueue(new MockResponse().setResponseCode(500));
        assertThat(new DispatchRanking(properties).rank(spec).reason())
                .isEqualTo("Decision service unavailable: deterministic fallback");
    }
}
