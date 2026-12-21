package nl.metafactory.agents.runtime.registry;

import nl.metafactory.agents.runtime.registry.RegisteredRuntime.Status;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The registered runtimes (table {@code agent_runtimes}, V8). */
@Component
public class AgentRuntimeStore {

    private static final String SELECT =
            "SELECT id, name, base_url, status, registered_at, last_heartbeat_at FROM agent_runtimes";

    private final JdbcClient jdbc;

    public AgentRuntimeStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<RegisteredRuntime> list() {
        return jdbc.sql(SELECT + " ORDER BY lower(name), id").query(AgentRuntimeStore::row).list();
    }

    public Optional<RegisteredRuntime> find(String id) {
        return jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query(AgentRuntimeStore::row).optional();
    }

    /** Stores a runtime that just reported itself, and so is up; its first registration time is kept. */
    @Transactional
    public void register(String id, String name, String baseUrl, Instant now) {
        int updated = jdbc.sql("""
                        UPDATE agent_runtimes SET name = :name, base_url = :baseUrl, status = 'UP', last_heartbeat_at = :now
                        WHERE id = :id""")
                .param("id", id).param("name", name).param("baseUrl", baseUrl).param("now", Timestamp.from(now)).update();
        if (updated == 0) {
            jdbc.sql("""
                            INSERT INTO agent_runtimes (id, name, base_url, status, registered_at, last_heartbeat_at)
                            VALUES (:id, :name, :baseUrl, 'UP', :now, :now)""")
                    .param("id", id).param("name", name).param("baseUrl", baseUrl).param("now", Timestamp.from(now)).update();
        }
    }

    public void up(String id, Instant now) {
        jdbc.sql("UPDATE agent_runtimes SET status = 'UP', last_heartbeat_at = :now WHERE id = :id")
                .param("id", id).param("now", Timestamp.from(now)).update();
    }

    public void down(String id) {
        jdbc.sql("UPDATE agent_runtimes SET status = 'DOWN' WHERE id = :id").param("id", id).update();
    }

    /** Removes the runtime only while it is down, in one statement: a heartbeat may bring it up at any moment. */
    public boolean removeDown(String id) {
        return jdbc.sql("DELETE FROM agent_runtimes WHERE id = :id AND status = 'DOWN'").param("id", id).update() > 0;
    }

    private static RegisteredRuntime row(ResultSet rs, int n) throws SQLException {
        return new RegisteredRuntime(rs.getString(1), rs.getString(2), rs.getString(3), Status.valueOf(rs.getString(4)),
                rs.getTimestamp(5).toInstant(), rs.getTimestamp(6).toInstant());
    }
}
