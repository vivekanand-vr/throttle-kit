package dev.throttlekit.limiter.rules;

import java.util.List;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.throttlekit.limiter.error.ApiException;

/**
 * Rule management (control plane). Every change bumps the version, writes an audit row and, after
 * commit, announces the change to all nodes. All of that happens in one transaction.
 */
@Service
public class RuleService {

    private final RuleRepository rules;
    private final RuleAuditRepository audit;
    private final ApplicationEventPublisher events;
    private final ObjectMapper json;

    public RuleService(RuleRepository rules, RuleAuditRepository audit, ApplicationEventPublisher events,
                       ObjectMapper json) {
        this.rules = rules;
        this.audit = audit;
        this.events = events;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<Rule> list() {
        return rules.findAll();
    }

    @Transactional(readOnly = true)
    public Rule get(String name) {
        return rules.findByName(name).orElseThrow(() -> ApiException.ruleNotFound(name));
    }

    @Transactional
    public Rule create(RuleDefinition definition, String actor) {
        RuleValidator.validate(definition);
        UUID id;
        try {
            id = rules.insert(definition);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("rule_exists", "A rule named '" + definition.name() + "' already exists");
        }
        Rule created = get(definition.name());
        ObjectNode diff = diff(created.name());
        diff.set("after", json.valueToTree(snapshot(created)));
        audit.insert(id, actor, "CREATED", diff);
        events.publishEvent(new RuleChangedEvent(created.name(), created.version(), false));
        return created;
    }

    /**
     * Replaces a rule. The name can't change.
     *
     * @param expectedVersion from {@code If-Match}; null skips the check
     */
    @Transactional
    public Rule update(String name, RuleDefinition definition, Long expectedVersion, String actor) {
        if (!name.equals(definition.name())) {
            throw ApiException.badRequest("name can't be changed (path says '" + name + "', body says '"
                    + definition.name() + "')");
        }
        RuleValidator.validate(definition);
        Rule before = get(name);
        UUID id = rules.update(name, definition, expectedVersion).orElseThrow(() -> new ApiException(
                HttpStatus.PRECONDITION_FAILED, "version_mismatch",
                "Rule '" + name + "' was changed by someone else (expected version " + expectedVersion
                        + "). Reload it and try again."));
        Rule after = get(name);
        audit.insert(id, actor, "UPDATED", changes(before, after));
        events.publishEvent(new RuleChangedEvent(name, after.version(), false));
        return after;
    }

    @Transactional
    public Rule setEnabled(String name, boolean enabled, String actor) {
        Rule before = get(name);
        if (before.enabled() == enabled) {
            return before;
        }
        rules.setEnabled(name, enabled);
        Rule after = get(name);
        ObjectNode diff = diff(name);
        diff.putArray("enabled").add(before.enabled()).add(enabled);
        audit.insert(after.id(), actor, enabled ? "ENABLED" : "DISABLED", diff);
        events.publishEvent(new RuleChangedEvent(name, after.version(), false));
        return after;
    }

    @Transactional
    public void delete(String name, String actor) {
        Rule before = get(name);
        rules.delete(name);
        ObjectNode diff = diff(name);
        diff.set("before", json.valueToTree(snapshot(before)));
        audit.insert(before.id(), actor, "DELETED", diff);
        events.publishEvent(new RuleChangedEvent(name, before.version() + 1, true));
    }

    @Transactional(readOnly = true)
    public List<AuditEntry> auditLog(String ruleName, int limit) {
        return audit.find(ruleName, limit);
    }

    // ------------------------------------------------------------------ audit diffs

    private ObjectNode diff(String ruleName) {
        ObjectNode node = json.createObjectNode();
        node.put("rule", ruleName);
        return node;
    }

    /** {@code {"rule": "...", "limitCount": [100, 200], ...}}: only the fields that changed. */
    private ObjectNode changes(Rule before, Rule after) {
        ObjectNode diff = diff(after.name());
        ObjectNode b = json.valueToTree(snapshot(before));
        ObjectNode a = json.valueToTree(snapshot(after));
        a.fieldNames().forEachRemaining(field -> {
            if (!a.get(field).equals(b.get(field))) {
                diff.putArray(field).add(b.get(field)).add(a.get(field));
            }
        });
        return diff;
    }

    private static RuleSnapshot snapshot(Rule r) {
        return new RuleSnapshot(r.description(), r.algorithm().name(), r.limitCount(), r.windowSeconds(), r.burst(),
                r.failureMode().name(), r.enabled(), List.copyOf(r.overrides().values()));
    }

    private record RuleSnapshot(String description, String algorithm, int limitCount, int windowSeconds,
                                Integer burst, String failureMode, boolean enabled, List<RuleOverride> overrides) {}
}
