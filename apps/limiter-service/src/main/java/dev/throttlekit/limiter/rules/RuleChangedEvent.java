package dev.throttlekit.limiter.rules;

/** Raised inside the transaction that changed a rule; handled after it commits. */
public record RuleChangedEvent(String ruleId, long version, boolean deleted) {}
