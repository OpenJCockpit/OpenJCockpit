package nl.metafactory.agents.runtime.registry;

import jakarta.servlet.http.HttpServletRequest;
import nl.metafactory.agents.config.SecurityConfig;
import nl.metafactory.agents.runtime.AgentRuntimeProperties;
import nl.metafactory.agents.runtime.registry.RegisteredRuntime.Status;
import nl.metafactory.common.agentdefinition.Identifiers;
import nl.metafactory.common.agentruntime.AgentRuntimeApi;
import nl.metafactory.common.agentruntime.AgentRuntimeRegistration;
import nl.metafactory.common.http.HttpRelay;
import nl.metafactory.common.oauth.ServiceRestClients;
import nl.metafactory.common.security.ServiceCallers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * The runtimes that reported themselves, and the way to each one's management frontend and API. Only the runtimes'
 * service identity may register; the token of the signed-in user goes along to the management API, where the runtime
 * checks the role again.
 */
@RestController
public class AgentRuntimeRegistryController {

    private static final Logger log = LoggerFactory.getLogger(AgentRuntimeRegistryController.class);

    static final String RUNTIMES = "/api/agent-runtimes";
    static final String UNKNOWN = "Unknown agent runtime";
    static final String STILL_UP = "The agent runtime is up; stop it before deleting it";

    private static final int MAX_NAME = 100;

    public record RuntimeView(String id, String name, Status status, Instant registeredAt, Instant lastHeartbeatAt) {
    }

    private final AgentRuntimeStore store;
    private final AgentRuntimeProperties properties;
    private final boolean keycloak;
    private final HttpRelay relay = new HttpRelay(Duration.ofSeconds(5), Duration.ofSeconds(30));

    public AgentRuntimeRegistryController(AgentRuntimeStore store, AgentRuntimeProperties properties,
                                          @Value("${" + SecurityConfig.KEYCLOAK_ENABLED + ":true}") boolean keycloak) {
        this.store = store;
        this.properties = properties;
        this.keycloak = keycloak;
    }

    @PutMapping(AgentRuntimeApi.RUNTIME_REGISTRATION)
    public ResponseEntity<Void> register(@PathVariable String runtimeId, @RequestBody AgentRuntimeRegistration registration,
                                         @AuthenticationPrincipal Jwt jwt) {
        if (keycloak && !ServiceCallers.is(jwt, properties.getRuntimeClientId())) {
            log.warn("agent-runtime.registration.denied caller={}", ServiceCallers.clientId(jwt));
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        String name = registration.name() == null ? "" : registration.name().strip();
        if (!Identifiers.isSlug(runtimeId) || name.isEmpty() || name.length() > MAX_NAME) {
            return ResponseEntity.badRequest().build();
        }
        String baseUrl;
        try {
            baseUrl = ServiceRestClients.normalizeBaseUrl(registration.baseUrl());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
        store.find(runtimeId).filter(known -> !known.baseUrl().equals(baseUrl)).ifPresent(known ->
                log.warn("agent-runtime.registration.moved id={}: another address than before; ids must be unique", runtimeId));
        store.register(runtimeId, name, baseUrl, Instant.now());
        return ResponseEntity.noContent().build();
    }

    @GetMapping(RUNTIMES)
    public List<RuntimeView> list() {
        return store.list().stream().map(runtime -> new RuntimeView(runtime.id(), runtime.name(), runtime.status(),
                runtime.registeredAt(), runtime.lastHeartbeatAt())).toList();
    }

    /** Forgets a runtime that is gone. One that is up would register itself again, so that is refused. */
    @DeleteMapping(RUNTIMES + "/{id}")
    public ResponseEntity<Void> delete(@PathVariable String id, @AuthenticationPrincipal Jwt jwt) {
        if (!store.removeDown(id)) {
            throw store.find(id).isPresent() ? new ResponseStatusException(HttpStatus.CONFLICT, STILL_UP)
                    : new ResponseStatusException(HttpStatus.NOT_FOUND, UNKNOWN);
        }
        log.info("agent-runtime.deleted id={} by={}", id, jwt == null ? null : jwt.getSubject());
        return ResponseEntity.noContent().build();
    }

    /** The runtime's frontend: static files, public like the dashboard's own. */
    @GetMapping(RUNTIMES + "/{id}/ui/**")
    public ResponseEntity<byte[]> ui(@PathVariable String id, HttpServletRequest request) {
        return forward(id, "/ui/", "/management-ui/", request, null, false);
    }

    @RequestMapping(path = RUNTIMES + "/{id}/management/**",
            method = {RequestMethod.GET, RequestMethod.POST, RequestMethod.PUT, RequestMethod.DELETE})
    public ResponseEntity<byte[]> management(@PathVariable String id, HttpServletRequest request,
                                             @RequestBody(required = false) byte[] body) {
        return forward(id, "/management/", "/api/management/", request, body, true);
    }

    private ResponseEntity<byte[]> forward(String id, String from, String to, HttpServletRequest request, byte[] body,
                                           boolean authorized) {
        String path = HttpRelay.remainder(request, RUNTIMES + "/" + id + from)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found"));
        var runtime = store.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, UNKNOWN));
        return relay.forward(request, body, runtime.baseUrl() + to + path, authorized);
    }
}
