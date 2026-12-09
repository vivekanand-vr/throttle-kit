package dev.throttlekit.limiter.rules;

/** What a rule does when ThrottleKit can't reach Redis (docs/PRODUCT.md §14). Enforced in Phase 4. */
public enum FailureMode {
    FAIL_OPEN,
    FAIL_CLOSED
}
