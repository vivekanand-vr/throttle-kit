/**
 * What happens when Redis fails or slows down (Phase 4, docs/PRODUCT.md §14): {@link
 * dev.throttlekit.limiter.resilience.RedisGuard} (circuit breaker + bulkhead around each hot-path call) and
 * {@link dev.throttlekit.limiter.resilience.LocalFallbackLimiter} (per-node in-memory limits for FAIL_OPEN rules).
 */
package dev.throttlekit.limiter.resilience;
