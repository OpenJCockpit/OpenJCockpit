package nl.metafactory.aicontrol.api;

import jakarta.servlet.http.HttpServletRequest;
import nl.metafactory.aicontrol.client.AgentRuntimeDto;
import nl.metafactory.aicontrol.client.EmbabelAgentClient;
import nl.metafactory.aicontrol.generated.api.AgentRuntimesApi;
import nl.metafactory.common.http.HttpRelay;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.List;

/**
 * The registered agent runtimes (Runtime Management), and the way to each one's management frontend and API. Both go
 * through embabel-agent-service, which knows the runtimes' addresses.
 */
@RestController
public class AgentRuntimeController implements AgentRuntimesApi {

    private static final String RUNTIMES = "/api/agent-runtimes/";

    private final EmbabelAgentClient client;
    private final String agentService;
    private final HttpRelay relay = new HttpRelay(Duration.ofSeconds(5), Duration.ofSeconds(60));

    public AgentRuntimeController(EmbabelAgentClient client,
                                  @Value("${openjcockpit.embabel-agent-service.base-url}") String agentService) {
        this.client = client;
        this.agentService = agentService;
    }

    @Override
    public ResponseEntity<List<AgentRuntimeDto>> listAgentRuntimes() {
        return ResponseEntity.ok(client.listAgentRuntimes());
    }

    @Override
    public ResponseEntity<Void> deleteAgentRuntime(String id) {
        client.deleteAgentRuntime(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping(RUNTIMES + "{id}/ui/**")
    public ResponseEntity<byte[]> ui(HttpServletRequest request) {
        return forward(request, null, false);
    }

    @RequestMapping(path = RUNTIMES + "{id}/management/**",
            method = {RequestMethod.GET, RequestMethod.POST, RequestMethod.PUT, RequestMethod.DELETE})
    public ResponseEntity<byte[]> management(HttpServletRequest request, @RequestBody(required = false) byte[] body) {
        return forward(request, body, true);
    }

    private ResponseEntity<byte[]> forward(HttpServletRequest request, byte[] body, boolean authorized) {
        String path = HttpRelay.remainder(request, RUNTIMES)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found"));
        return relay.forward(request, body, agentService + RUNTIMES + path, authorized);
    }
}
