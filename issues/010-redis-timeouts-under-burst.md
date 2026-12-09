# Redis command timeouts under a burst on one shared connection

**Type:** Follow-up (Phase 4 / Phase 8) · **Severity:** Medium · **Area:** Redis client configuration, resilience
**Labels:** `performance`, `resilience`

## What's wrong

In Phase 2, firing 1,000 `EVALSHA` calls at once made many of them fail with
`Redis command timed out` (`spring.data.redis.timeout: 200ms`). All calls share one Lettuce connection,
so the ones at the back of the queue wait longer than the timeout, especially while the JVM is still warming up.
The algorithm tests now use a 5 s timeout because they test correctness, not latency. See `docs/design.md`.

Today, a timeout reaches the caller as `503 service_unavailable`.

## Suggested fix

- **Phase 4:** wrap Redis calls in the Resilience4j time limiter (50 ms), circuit breaker and bulkhead
  already configured in `application.yml`, and apply each rule's `failure_mode` instead of returning 503.
- **Phase 8:** measure p99 with one pipelined connection against a small connection pool
  (`spring.data.redis.lettuce.pool.*`, needs `commons-pool2`) under the k6 spike scenario.

## Done when

- A burst never produces a 503 from `/v1/check`; the rule's failure policy decides instead.
- `docs/benchmarks.md` records p99 for both connection setups.
