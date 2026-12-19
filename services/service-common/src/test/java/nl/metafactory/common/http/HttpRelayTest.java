package nl.metafactory.common.http;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class HttpRelayTest {

    private final HttpRelay relay = new HttpRelay(Duration.ofSeconds(2), Duration.ofSeconds(5));
    private final List<String> received = new ArrayList<>();
    private HttpServer server;
    private String base;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            var headers = exchange.getRequestHeaders();
            received.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " auth="
                    + headers.getFirst("Authorization") + " type=" + headers.getFirst("Content-Type") + " cookie="
                    + headers.getFirst("Cookie") + " body="
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.getResponseHeaders().add("Content-Type", "text/javascript");
            exchange.getResponseHeaders().add("Cache-Control", "no-store");
            exchange.getResponseHeaders().add("Set-Cookie", "a=b");
            exchange.getResponseHeaders().add("Location", "http://elsewhere/");
            byte[] answer = "answer".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(exchange.getRequestURI().getPath().equals("/moved") ? 302 : 409, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static MockHttpServletRequest request(String method, String path) {
        var request = new MockHttpServletRequest(method, path);
        request.addHeader("Authorization", "Bearer user");
        request.addHeader("Cookie", "session=1");
        return request;
    }

    @Test
    void passesTheRequestAndTheAnswerOnUnchanged() {
        var request = request("PUT", "/x");
        request.setContentType("application/json");
        request.setQueryString("revision=ab12");

        var answer = relay.forward(request, "{}".getBytes(StandardCharsets.UTF_8), base + "/files/a", true);

        assertThat(received).containsExactly("PUT /files/a?revision=ab12 auth=Bearer user type=application/json cookie=null body={}");
        assertThat(answer.getStatusCode().value()).isEqualTo(409);
        assertThat(answer.getBody()).asString(StandardCharsets.UTF_8).isEqualTo("answer");
        assertThat(answer.getHeaders().getFirst("Content-Type")).isEqualTo("text/javascript");
        assertThat(answer.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        assertThat(answer.getHeaders().getFirst("Set-Cookie")).isNull();
    }

    @Test
    void aPublicRequestCarriesNoTokenAndARedirectIsNotFollowed() {
        var answer = relay.forward(request("GET", "/x"), null, base + "/moved", false);

        assertThat(answer.getStatusCode().value()).isEqualTo(302);
        assertThat(received).singleElement().asString().contains("auth=null");
    }

    @Test
    void anUnreachableServiceIsABadGatewayThatNamesNoHost() {
        server.stop(0);
        var answer = relay.forward(request("GET", "/x"), null, base + "/", true);

        assertThat(answer.getStatusCode().value()).isEqualTo(502);
        assertThat(answer.getBody()).asString(StandardCharsets.UTF_8).contains("SERVICE_UNAVAILABLE").doesNotContain("127.0.0.1");
    }

    @Test
    void anInterruptedCallKeepsTheInterrupt() {
        Thread.currentThread().interrupt();
        var answer = relay.forward(request("GET", "/x"), null, base + "/", true);

        assertThat(Thread.interrupted()).isTrue();
        assertThat(answer.getStatusCode().value()).isEqualTo(502);
    }

    @Test
    void onlyPlainPathsAndQueriesPass() {
        for (String path : List.of("../secret", "a/../b", "a//b", "/a", "%2e%2e/a", ".hidden", "a;b", "a b", "http://x")) {
            assertThat(HttpRelay.remainder(request("GET", "/ui/" + path), "/ui/")).as(path).isEmpty();
        }
        assertThat(HttpRelay.remainder(request("GET", "/ui/assets/_virtual_mf-a.js"), "/ui/")).contains("assets/_virtual_mf-a.js");
        assertThat(HttpRelay.remainder(request("GET", "/ui/"), "/ui/")).contains("");
        assertThat(HttpRelay.remainder(request("GET", "/other"), "/ui/")).isEmpty();

        var request = request("GET", "/x");
        request.setQueryString("a=%0d");
        assertThat(relay.forward(request, null, base, true).getStatusCode().value()).isEqualTo(400);
        assertThat(received).isEmpty();
    }
}
