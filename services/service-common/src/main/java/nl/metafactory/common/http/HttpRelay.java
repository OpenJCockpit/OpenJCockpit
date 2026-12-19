package nl.metafactory.common.http;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Passes a request on to another service and its answer back, whatever the status. Only the headers named here cross;
 * the caller's {@code Authorization} only on request. Redirects are returned, never followed.
 */
public final class HttpRelay {

    private static final Logger log = LoggerFactory.getLogger(HttpRelay.class);

    private static final List<String> REQUEST_HEADERS = List.of(HttpHeaders.ACCEPT, HttpHeaders.CONTENT_TYPE);
    private static final List<String> RESPONSE_HEADERS = List.of(HttpHeaders.CONTENT_TYPE, HttpHeaders.CACHE_CONTROL);

    /** Plain file and id names; no escapes, no empty or dot-only segments. */
    private static final Pattern SAFE_PATH = Pattern.compile("(?:[A-Za-z0-9_-][A-Za-z0-9._-]*(?:/|$))*");
    private static final Pattern SAFE_QUERY = Pattern.compile("[A-Za-z0-9._=&-]*");

    private final Duration readTimeout;
    private final HttpClient http;

    public HttpRelay(Duration connectTimeout, Duration readTimeout) {
        this.readTimeout = readTimeout;
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** The part of the request path after {@code prefix}; empty when it is not a plain relative path. */
    public static Optional<String> remainder(HttpServletRequest request, String prefix) {
        String path = request.getRequestURI();
        if (!path.startsWith(prefix)) {
            return Optional.empty();
        }
        return Optional.of(path.substring(prefix.length())).filter(rest -> SAFE_PATH.matcher(rest).matches());
    }

    public ResponseEntity<byte[]> forward(HttpServletRequest request, byte[] body, String target, boolean authorized) {
        String query = request.getQueryString();
        if (query != null && !SAFE_QUERY.matcher(query).matches()) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "The query is not supported");
        }
        var outgoing = HttpRequest.newBuilder(URI.create(query == null ? target : target + "?" + query))
                .timeout(readTimeout)
                .method(request.getMethod(), body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofByteArray(body));
        REQUEST_HEADERS.forEach(name -> copy(request, name, outgoing));
        if (authorized) {
            copy(request, HttpHeaders.AUTHORIZATION, outgoing);
        }
        try {
            HttpResponse<byte[]> answer = http.send(outgoing.build(), HttpResponse.BodyHandlers.ofByteArray());
            var headers = new HttpHeaders();
            RESPONSE_HEADERS.forEach(name -> answer.headers().firstValue(name).ifPresent(value -> headers.set(name, value)));
            return ResponseEntity.status(answer.statusCode()).headers(headers).body(answer.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return unreachable(e);
        } catch (IOException e) {
            return unreachable(e);
        }
    }

    private static void copy(HttpServletRequest request, String name, HttpRequest.Builder outgoing) {
        String value = request.getHeader(name);
        if (value != null) {
            outgoing.setHeader(name, value);
        }
    }

    private static ResponseEntity<byte[]> unreachable(Exception e) {
        // the exception text can name an internal host, so only its type is logged and nothing is returned
        log.warn("http-relay.failed error={}", e.getClass().getSimpleName());
        return error(HttpStatus.BAD_GATEWAY, "SERVICE_UNAVAILABLE", "The service could not be reached");
    }

    private static ResponseEntity<byte[]> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}").getBytes(StandardCharsets.UTF_8));
    }
}
