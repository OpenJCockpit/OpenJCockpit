package nl.metafactory.agents.runtime.registry;

import nl.metafactory.agents.runtime.registry.RegisteredRuntime.Status;
import nl.metafactory.common.oauth.ServiceRestClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;

/**
 * Asks every registered runtime whether it is ready, from its registration on. A runtime that cannot be reached or says
 * it is not ready is down until it answers again. Sends no token: readiness is public.
 */
@Component
public class AgentRuntimeHeartbeat {

    private static final Logger log = LoggerFactory.getLogger(AgentRuntimeHeartbeat.class);

    private static final String READINESS = "/actuator/health/readiness";

    private final AgentRuntimeStore store;
    private final RestClient http;

    public AgentRuntimeHeartbeat(AgentRuntimeStore store,
                                 @Value("${openjcockpit.agent-runtime.heartbeat-timeout:3s}") Duration timeout) {
        this.store = store;
        // each call names the runtime's own absolute URL
        this.http = ServiceRestClients.create("http://runtime.invalid", timeout, timeout);
    }

    @Scheduled(fixedDelayString = "${openjcockpit.agent-runtime.heartbeat-interval:10s}")
    public void beat() {
        // in parallel, so one hanging runtime does not delay the status of the others
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            store.list().forEach(runtime -> executor.execute(() -> check(runtime)));
        }
    }

    private void check(RegisteredRuntime runtime) {
        boolean ready = ready(runtime);
        if (ready) {
            store.up(runtime.id(), Instant.now());
        } else if (runtime.status() == Status.UP) {
            store.down(runtime.id());
        }
        if (ready != (runtime.status() == Status.UP)) {
            log.info("agent-runtime.heartbeat id={} status={}", runtime.id(), ready ? Status.UP : Status.DOWN);
        }
    }

    private boolean ready(RegisteredRuntime runtime) {
        try {
            http.get().uri(java.net.URI.create(runtime.baseUrl() + READINESS)).retrieve().toBodilessEntity();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
