package nl.metafactory.agents.ops;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * `docker compose up` runs the runtime as its own container: own image, port and task-store database, no shared
 * volume, the agent service and its own public A2A address by configurable URL, and LiteLLM routing A2A
 * agents to it. The image is the released one of the OpenJCockpit-Agent-Runtime repository.
 */
class ComposeRuntimeWiringContractTest {

    static final Path ROOT = Path.of("../..");
    static final String RUNTIME_IMAGE = "ghcr.io/openjcockpit/embabel-agent-runtime:";
    static final String DEFINITIONS_OVERLAY = "docker-compose.agent-definitions.yml";

    static JsonNode yaml(String file) throws IOException {
        return YAMLMapper.builder().build().readTree(Files.newInputStream(ROOT.resolve(file)));
    }

    static JsonNode services() throws IOException {
        return yaml("docker-compose.yml").path("services");
    }

    @Test
    void theRuntimeIsPulledAsItsReleasedImageInASeparateContainer() throws IOException {
        JsonNode runtime = services().path("embabel-agent-runtime");
        assertThat(runtime.has("build")).isFalse();
        // A release tag, optionally pinned to its digest (Renovate pins images as <tag>@sha256:<digest>).
        assertThat(runtime.path("image").asString())
                .matches(Pattern.quote(RUNTIME_IMAGE) + "v\\d+\\.\\d+\\.\\d+(@sha256:[0-9a-f]{64})?");
        assertThat(runtime.path("container_name").asString()).isEqualTo("openjcockpit-embabel-runtime");
        assertThat(runtime.path("ports").get(0).asString()).isEqualTo("8092:8082");
        assertThat(runtime.path("healthcheck").path("test").valueStream().map(JsonNode::asString).toList())
                .containsExactly("CMD", "/usr/local/bin/healthcheck.sh", "8082");
        assertThat(Files.exists(ROOT.resolve("services/embabel-agent-runtime"))).as("the runtime left this repository")
                .isFalse();
    }

    @Test
    void theRuntimeHasOnlyItsOwnTaskStoreDatabaseNoSharedVolumeAndNoStartDependencyOnTheAgentService()
            throws IOException {
        JsonNode runtime = services().path("embabel-agent-runtime");
        JsonNode env = runtime.path("environment");
        // its own database (A2A tasks), never the agent service's: the services share no schema
        assertThat(env.path("DB_URL").asString()).isEqualTo("jdbc:postgresql://postgres:5432/agent_runtime");
        assertThat(env.path("DB_USERNAME").asString()).isEqualTo("agent_runtime_app")
                .isNotEqualTo(services().path("embabel-agent-service").path("environment").path("DB_USERNAME")
                        .asString());
        assertThat(runtime.path("depends_on").path("postgres-init").path("condition").asString())
                .isEqualTo("service_completed_successfully");
        assertThat(runtime.path("depends_on").has("embabel-agent-service")).isFalse();
        assertThat(runtime.has("volumes")).isFalse();
    }

    @Test
    void localDefinitionsAreMountedOnlyThroughTheOptInOverlay() throws IOException {
        JsonNode overlay = yaml(DEFINITIONS_OVERLAY).path("services");
        assertThat(overlay.propertyNames()).containsExactly("embabel-agent-runtime");
        assertThat(overlay.path("embabel-agent-runtime").path("volumes").valueStream().map(JsonNode::asString).toList())
                .containsExactly("${AGENT_RUNTIME_DIR:-../OpenJCockpit-Agent-Runtime}/embabel-agent-runtime/agent-definitions"
                        + ":/agent-definitions:ro");
        assertThat(services().path("embabel-agent-runtime").path("environment").path("AGENT_DEFINITIONS_LOCAL_ROOT")
                .asString()).isEqualTo("/agent-definitions");
    }

    @Test
    void everyCrossServiceAddressIsConfigurable() throws IOException {
        JsonNode services = services();
        JsonNode env = services.path("embabel-agent-runtime").path("environment");
        assertThat(env.path("SPRING_PROFILES_ACTIVE").asString()).isEqualTo("local");
        assertThat(env.path("EMBABEL_AGENT_SERVICE_BASE_URL").asString())
                .isEqualTo("${EMBABEL_AGENT_SERVICE_BASE_URL:-http://embabel-agent-service:8081}");
        assertThat(env.path("A2A_PUBLIC_BASE_URL").asString())
                .isEqualTo("${A2A_PUBLIC_BASE_URL:-http://embabel-agent-runtime:8082}");
        assertThat(env.path("ENABLE_KEYCLOAK").asString()).isEqualTo("${ENABLE_KEYCLOAK:-true}");
        assertThat(env.path("KEYCLOAK_URL").asString()).isEqualTo("${KEYCLOAK_URL:-http://keycloak:8080}");
        assertThat(env.path("KEYCLOAK_REALM").asString()).isEqualTo("${KEYCLOAK_REALM:-openjcockpit}");
        assertThat(env.path("KEYCLOAK_CLIENT_ID").asString())
                .isEqualTo("${AGENT_RUNTIME_CLIENT_ID:-openjcockpit-agent-runtime}");
        assertThat(env.path("KEYCLOAK_ISSUER").asString())
                .isEqualTo("${KEYCLOAK_ISSUER:-http://localhost:8080/realms/${KEYCLOAK_REALM:-openjcockpit}}");
        assertThat(env.path("AGENT_RUNTIME_CLIENT_SECRET").asString())
                .isEqualTo(services.path("local-seed").path("environment").path("AGENT_RUNTIME_CLIENT_SECRET").asString());
        assertThat(env.path("LITELLM_VIRTUAL_KEY").asString())
                .isEqualTo(services.path("local-seed").path("environment").path("LITELLM_VIRTUAL_KEY").asString());
    }

    @Test
    void theBackendServicesShareTheKeycloakSettingsEachWithItsOwnClient() throws IOException {
        JsonNode services = services();
        JsonNode runtime = services.path("embabel-agent-runtime").path("environment");
        for (String name : new String[] {"embabel-agent-service", "ai-control-service"}) {
            JsonNode service = services.path(name).path("environment");
            for (String shared : new String[] {"ENABLE_KEYCLOAK", "KEYCLOAK_URL", "KEYCLOAK_REALM", "KEYCLOAK_ISSUER"}) {
                assertThat(service.path(shared).asString()).as(name + " " + shared)
                        .isEqualTo(runtime.path(shared).asString());
            }
        }
        assertThat(services.path("embabel-agent-service").path("environment").path("KEYCLOAK_CLIENT_ID").asString())
                .isEqualTo("${AGENT_SERVICE_CLIENT_ID:-openjcockpit-agent-service}");
    }

    @Test
    void litellmForwardsToTheAddressComposeAdvertises() throws IOException {
        String advertised = services().path("embabel-agent-runtime").path("environment").path("A2A_PUBLIC_BASE_URL")
                .asString().replaceAll("\\$\\{[A-Z0-9_]+:-(.*)}", "$1");
        assertThat(advertised).isEqualTo("http://embabel-agent-runtime:8082");
        int agents = 0;
        for (JsonNode agent : yaml("infrastructure/litellm/config.yaml").path("agents")) {
            assertThat(agent.path("agent_card_params").path("url").asString())
                    .isEqualTo(advertised + "/a2a/" + agent.path("agent_name").asString());
            agents++;
        }
        assertThat(agents).isEqualTo(4);
    }

    @Test
    void theRuntimesLocalProfileMatchesTheComposeAddresses() throws IOException {
        JsonNode profile = YAMLMapper.builder().build().readTree(Files.newInputStream(
                AgentRuntimeCheckout.module().resolve("src/main/resources/application-local.yml")));
        String advertised = profile.path("openjcockpit").path("agent-definitions").path("a2a")
                .path("public-base-url").asString().replaceAll("\\$\\{[A-Z0-9_]+:(.*)}", "$1");
        assertThat(advertised).isEqualTo("http://embabel-agent-runtime:8082");
        assertThat(profile.path("openjcockpit").path("agent-service").path("base-url").asString())
                .isEqualTo("${EMBABEL_AGENT_SERVICE_BASE_URL:http://embabel-agent-service:8081}");
    }
}
