package nl.metafactory.agents.workflow;

import nl.metafactory.agents.workflow.agents.AgentRef;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Read-only access to the retired linking table ({@code workflow_agent_refs_legacy}, renamed by V8). The
 * release before the workflow graph kept a workflow's agent order only there; a definition file from that
 * release has no graph, so this is where its agents come from when its graph is first built.
 */
@Component
public class LegacyAgentLinks {

    private final JdbcClient jdbc;

    public LegacyAgentLinks(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The workflow's agent reference keys in execution order; empty when none were linked. */
    public List<String> find(String workflowId) {
        if (workflowId == null) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT source, provider, agent_id FROM workflow_agent_refs_legacy
                        WHERE workflow_id = :workflow ORDER BY position""")
                .param("workflow", workflowId)
                .query((rs, n) -> new AgentRef(
                        AgentRef.Source.valueOf(rs.getString(1)),
                        rs.getString(2), rs.getString(3)).key())
                .list();
    }
}
