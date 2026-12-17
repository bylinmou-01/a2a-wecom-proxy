package com.example.a2awecom.session;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * Default store: any JDBC database through Spring's JdbcTemplate. Out of the box an H2 file
 * database under ./data (survives restarts, no server). Point spring.datasource.* at MySQL or
 * PostgreSQL in production; the table is created by schema.sql.
 */
public class JdbcSessionStore implements SessionStore {

    private static final RowMapper<Session> ROW = (rs, i) -> new Session(
            rs.getString("session_key"), rs.getString("context_id"), rs.getString("task_id"),
            rs.getString("task_state"), rs.getString("user_id"), rs.getInt("turns"),
            rs.getLong("created_at"), rs.getLong("updated_at"));

    private final JdbcTemplate jdbc;
    private final double ttlHours;

    public JdbcSessionStore(JdbcTemplate jdbc, double ttlHours) {
        this.jdbc = jdbc;
        this.ttlHours = ttlHours;
    }

    @Override
    public Optional<Session> get(String key) {
        List<Session> rows = jdbc.query("SELECT * FROM proxy_session WHERE session_key = ?", ROW, key);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Session s = rows.get(0);
        if (s.expired(ttlHours)) {
            delete(key);
            return Optional.empty();
        }
        return Optional.of(s);
    }

    @Override
    public void save(Session s) {
        int n = jdbc.update("UPDATE proxy_session SET context_id = ?, task_id = ?, task_state = ?, user_id = ?, "
                        + "turns = ?, updated_at = ? WHERE session_key = ?",
                s.contextId(), s.taskId(), s.taskState(), s.userId(), s.turns(), s.updatedAt(), s.key());
        if (n == 0) {
            jdbc.update("INSERT INTO proxy_session (session_key, context_id, task_id, task_state, user_id, turns, "
                            + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    s.key(), s.contextId(), s.taskId(), s.taskState(), s.userId(), s.turns(), s.createdAt(),
                    s.updatedAt());
        }
    }

    @Override
    public boolean delete(String key) {
        return jdbc.update("DELETE FROM proxy_session WHERE session_key = ?", key) > 0;
    }

    @Override
    public List<Session> all() {
        return jdbc.query("SELECT * FROM proxy_session ORDER BY updated_at DESC", ROW);
    }
}
