package dev.throttlekit.limiter.rules;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import dev.throttlekit.limiter.algorithm.Algorithm;

/** Postgres access for {@code rate_rule} and {@code rule_override} (Flyway V1). */
@Repository
public class RuleRepository {

    private static final String RULE_COLUMNS = """
            id, name, description, algorithm, limit_count, window_seconds, burst,
            failure_mode, enabled, version, created_at, updated_at""";

    private final JdbcClient jdbc;

    public RuleRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Rule> findAll() {
        List<RuleRow> rows = jdbc.sql("SELECT " + RULE_COLUMNS + " FROM rate_rule ORDER BY name")
                .query(RuleRepository::mapRow).list();
        Map<UUID, List<RuleOverride>> overrides = new HashMap<>();
        jdbc.sql("SELECT rule_id, match_value, limit_count, window_seconds, burst FROM rule_override ORDER BY match_value")
                .query((rs, n) -> {
                    overrides.computeIfAbsent(rs.getObject("rule_id", UUID.class), k -> new ArrayList<>())
                            .add(mapOverride(rs));
                    return null;
                }).list();
        return rows.stream().map(r -> r.toRule(overrides.getOrDefault(r.id(), List.of()))).toList();
    }

    /** Just the names, for answering "no such rule" without a query per unknown name (issue 004). */
    public List<String> findAllNames() {
        return jdbc.sql("SELECT name FROM rate_rule").query(String.class).list();
    }

    public Optional<Rule> findByName(String name) {
        return jdbc.sql("SELECT " + RULE_COLUMNS + " FROM rate_rule WHERE name = :name")
                .param("name", name)
                .query(RuleRepository::mapRow).optional()
                .map(row -> row.toRule(overridesOf(row.id())));
    }

    /** @throws org.springframework.dao.DuplicateKeyException if the name is taken */
    public UUID insert(RuleDefinition d) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO rate_rule (id, name, description, algorithm, limit_count, window_seconds, burst,
                                       failure_mode, enabled)
                VALUES (:id, :name, :description, :algorithm, :limitCount, :windowSeconds, :burst,
                        :failureMode, :enabled)""")
                .param("id", id)
                .param("name", d.name())
                .param("description", d.description())
                .param("algorithm", d.algorithm().name())
                .param("limitCount", d.limitCount())
                .param("windowSeconds", d.windowSeconds())
                .param("burst", d.burst())
                .param("failureMode", d.failureMode().name())
                .param("enabled", d.enabled())
                .update();
        insertOverrides(id, d.overrides());
        return id;
    }

    /**
     * Replaces a rule's settings and overrides, and bumps its version.
     *
     * @param expectedVersion if not null, only update when the stored version still matches
     * @return the rule id, or empty if no row matched (missing rule, or version changed meanwhile)
     */
    public Optional<UUID> update(String name, RuleDefinition d, Long expectedVersion) {
        String sql = """
                UPDATE rate_rule
                   SET description = :description, algorithm = :algorithm, limit_count = :limitCount,
                       window_seconds = :windowSeconds, burst = :burst, failure_mode = :failureMode,
                       enabled = :enabled, version = version + 1, updated_at = now()
                 WHERE name = :name""" + (expectedVersion != null ? " AND version = :expectedVersion" : "")
                + " RETURNING id";
        JdbcClient.StatementSpec statement = jdbc.sql(sql)
                .param("name", name)
                .param("description", d.description())
                .param("algorithm", d.algorithm().name())
                .param("limitCount", d.limitCount())
                .param("windowSeconds", d.windowSeconds())
                .param("burst", d.burst())
                .param("failureMode", d.failureMode().name())
                .param("enabled", d.enabled());
        if (expectedVersion != null) {
            statement = statement.param("expectedVersion", expectedVersion);
        }
        Optional<UUID> id = statement.query(UUID.class).optional();
        id.ifPresent(ruleId -> {
            jdbc.sql("DELETE FROM rule_override WHERE rule_id = :id").param("id", ruleId).update();
            insertOverrides(ruleId, d.overrides());
        });
        return id;
    }

    public boolean setEnabled(String name, boolean enabled) {
        return jdbc.sql("""
                UPDATE rate_rule SET enabled = :enabled, version = version + 1, updated_at = now()
                 WHERE name = :name""")
                .param("enabled", enabled).param("name", name).update() == 1;
    }

    /** Overrides go too (ON DELETE CASCADE). */
    public boolean delete(String name) {
        return jdbc.sql("DELETE FROM rate_rule WHERE name = :name").param("name", name).update() == 1;
    }

    private List<RuleOverride> overridesOf(UUID ruleId) {
        return jdbc.sql("""
                SELECT match_value, limit_count, window_seconds, burst
                  FROM rule_override WHERE rule_id = :id ORDER BY match_value""")
                .param("id", ruleId)
                .query((rs, n) -> mapOverride(rs)).list();
    }

    private void insertOverrides(UUID ruleId, List<RuleOverride> overrides) {
        for (RuleOverride o : overrides) {
            jdbc.sql("""
                    INSERT INTO rule_override (id, rule_id, match_value, limit_count, window_seconds, burst)
                    VALUES (:id, :ruleId, :match, :limitCount, :windowSeconds, :burst)""")
                    .param("id", UUID.randomUUID())
                    .param("ruleId", ruleId)
                    .param("match", o.match())
                    .param("limitCount", o.limitCount())
                    .param("windowSeconds", o.windowSeconds())
                    .param("burst", o.burst())
                    .update();
        }
    }

    private static RuleOverride mapOverride(ResultSet rs) throws SQLException {
        return new RuleOverride(rs.getString("match_value"), rs.getInt("limit_count"),
                rs.getInt("window_seconds"), rs.getObject("burst", Integer.class));
    }

    private static RuleRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new RuleRow(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getString("description"),
                Algorithm.valueOf(rs.getString("algorithm")),
                rs.getInt("limit_count"),
                rs.getInt("window_seconds"),
                rs.getObject("burst", Integer.class),
                FailureMode.valueOf(rs.getString("failure_mode")),
                rs.getBoolean("enabled"),
                rs.getLong("version"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private record RuleRow(UUID id, String name, String description, Algorithm algorithm, int limitCount,
                           int windowSeconds, Integer burst, FailureMode failureMode, boolean enabled,
                           long version, OffsetDateTime createdAt, OffsetDateTime updatedAt) {

        Rule toRule(List<RuleOverride> overrides) {
            return new Rule(id, name, description, algorithm, limitCount, windowSeconds, burst, failureMode,
                    enabled, version, createdAt.toInstant(), updatedAt.toInstant(), Rule.byMatch(overrides));
        }
    }
}
