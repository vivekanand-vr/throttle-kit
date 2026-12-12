package dev.throttlekit.limiter.auth;

/** Raised inside the transaction that revoked a key; handled only after it commits (issue 002). */
public record KeyRevokedEvent(String keyHash) {}
