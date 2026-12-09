package dev.throttlekit.limiter.rules;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Append-only log of rule changes ({@code rule_audit}). */
@Repository
public class RuleAuditRepository {

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public RuleAuditRepository(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void insert(UUID ruleId, String actor, String action, JsonNode diff) {
        jdbc.sql("""
                INSERT INTO rule_audit (rule_id, actor, action, diff)
                VALUES (:ruleId, :actor, :action, CAST(:diff AS jsonb))""")
                .param("ruleId", ruleId)
                .param("actor", actor)
                .param("action", action)
                .param("diff", diff.toString())
                .update();
    }

    /** Newest first. Filters by rule name (stored in the diff), so history survives a delete. */
    public List<AuditEntry> find(String ruleName, int limit) {
        String where = ruleName != null ? " WHERE diff ->> 'rule' = :rule" : "";
        JdbcClient.StatementSpec statement = jdbc.sql("""
                SELECT id, actor, action, diff::text AS diff, at FROM rule_audit""" + where
                + " ORDER BY at DESC, id DESC LIMIT :limit")
                .param("limit", limit);
        if (ruleName != null) {
            statement = statement.param("rule", ruleName);
        }
        return statement.query((rs, n) -> {
            JsonNode diff = parse(rs.getString("diff"));
            return new AuditEntry(rs.getLong("id"), diff.path("rule").asText(null), rs.getString("actor"),
                    rs.getString("action"), diff, rs.getObject("at", OffsetDateTime.class).toInstant());
        }).list();
    }

    private JsonNode parse(String text) {
        try {
            return json.readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt audit diff", e);
        }
    }
}
