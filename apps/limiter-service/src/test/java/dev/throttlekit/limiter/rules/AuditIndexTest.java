package dev.throttlekit.limiter.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;

import dev.throttlekit.limiter.support.SharedContainers;

/** Issue 006: filtering the audit log by rule name must be able to use an index. */
@SpringBootTest(properties = {"management.server.port=0", "spring.data.redis.timeout=2s"})
@ImportTestcontainers(SharedContainers.class)
@DisplayName("Audit log: filter by rule name uses an index")
class AuditIndexTest {

    @Autowired
    DataSource dataSource;

    @Autowired
    RuleAuditRepository audit;

    @Test
    @DisplayName("EXPLAIN of the audit query shows an index scan, not a sequential scan")
    void filterByRuleNameUsesTheIndex() throws Exception {
        for (int i = 0; i < 50; i++) {
            audit.insert(null, "test", "UPDATED", new com.fasterxml.jackson.databind.ObjectMapper()
                    .createObjectNode().put("rule", "rule-" + (i % 5)));
        }

        List<String> plan = new ArrayList<>();
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            // A 50-row table is always cheaper to scan; this asks the planner whether an index COULD serve the query.
            statement.execute("SET enable_seqscan = off");
            try (ResultSet rs = statement.executeQuery("""
                    EXPLAIN SELECT id, actor, action, diff::text AS diff, at FROM rule_audit
                    WHERE diff ->> 'rule' = 'rule-1' ORDER BY at DESC, id DESC LIMIT 50""")) {
                while (rs.next()) {
                    plan.add(rs.getString(1));
                }
            }
        }

        assertThat(String.join("\n", plan)).contains("idx_rule_audit_rule_name_at").doesNotContain("Seq Scan");
    }

    @Test
    @DisplayName("the repository query still returns the right rows, newest first")
    void queryStillWorks() {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        audit.insert(null, "a", "CREATED", json.createObjectNode().put("rule", "only-this"));
        audit.insert(null, "b", "UPDATED", json.createObjectNode().put("rule", "only-this"));
        audit.insert(null, "c", "CREATED", json.createObjectNode().put("rule", "something-else"));

        List<AuditEntry> entries = audit.find("only-this", 10);

        assertThat(entries).extracting(AuditEntry::actor).containsExactly("b", "a");
    }
}
