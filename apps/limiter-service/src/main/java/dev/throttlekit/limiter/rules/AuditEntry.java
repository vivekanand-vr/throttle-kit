package dev.throttlekit.limiter.rules;

import java.time.Instant;

import com.fasterxml.jackson.databind.JsonNode;

/** One row of {@code rule_audit}. {@code diff} always carries {@code "rule": <name>}. */
public record AuditEntry(long id, String ruleName, String actor, String action, JsonNode diff, Instant at) {}
