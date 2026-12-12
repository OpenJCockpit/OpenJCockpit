package nl.metafactory.agents.workflow;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;

/** V8 keeps the V4 linking table as {@code workflow_agent_refs_legacy}, so graph-less files keep their agents. */
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@DataJpaTest
class LegacyAgentLinksTest {

    @Autowired JdbcClient jdbc;
    @Autowired Flyway flyway;

    LegacyAgentLinks links;

    @BeforeEach
    void setUp() {
        links = new LegacyAgentLinks(jdbc);
    }

    @Test
    void v8RenamesTheTableAndKeepsTheRowsAWorkflowWasLinkedWithBeforeTheUpgrade() {
        // The previous release's schema (V1..V7) with a linked workflow, then the upgrade to V8.
        flyway.migrate();
        jdbc.sql("INSERT INTO workflow_agent_refs_legacy VALUES ('wf-1', 0, 'A2A', 'litellm', 'business-analyst')").update();
        jdbc.sql("INSERT INTO workflow_agent_refs_legacy VALUES ('wf-1', 1, 'LOCAL', NULL, 'triage')").update();
        jdbc.sql("INSERT INTO workflow_agent_refs_legacy VALUES ('wf-2', 0, 'LOCAL', NULL, 'other')").update();

        assertThat(links.find("wf-1")).containsExactly("a2a:litellm:business-analyst", "local:triage");
        assertThat(links.find("wf-2")).containsExactly("local:other");
        assertThat(links.find("wf-unknown")).isEmpty();
        assertThat(links.find(null)).isEmpty();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM information_schema.tables WHERE LOWER(table_name) = 'workflow_agent_refs'")
                .query(Long.class).single()).isZero();
    }
}
