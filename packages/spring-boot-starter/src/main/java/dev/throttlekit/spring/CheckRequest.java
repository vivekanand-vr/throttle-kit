package dev.throttlekit.spring;

/** Body of POST /v1/check. {@code tier} may be null. */
public record CheckRequest(String ruleId, String identity, int cost, String tier) {}
