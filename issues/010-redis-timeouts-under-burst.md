# Redis command timeouts under a burst on one shared connection

**Type:** Follow-up (Phase 8) · **Severity:** Low · **Status:** Phase 4 part done · **Area:** Redis client configuration, resilience
**Labels:** `performance`, `resilience`

## What's wrong

In Phase 2, firing 1,000 `EVALSHA` calls at once made many of them fail with
`Redis command timed out` (`spring.data.redis.timeout: 200ms`). All calls share one Lettuce connection,
so the ones at the back of the queue wait longer than the timeout, especially while the JVM is still warming up.
The algorithm tests now use a 5 s timeout because they test correctness, not latency. See `docs/design.md`.

**Update (Phase 4):** a timeout no longer reaches the caller as a 503. Redis calls go through the circuit
breaker and bulkhead with a 50 ms script timeout, and the rule's failure policy answers instead. What's
left is the Phase 8 measurement below.

## Suggested fix

- ~~Phase 4: timeout, circuit breaker, bulkhead and failure policy~~ (done).
- **Phase 8:** measure p99 with one pipelined connection against a small connection pool
  (`spring.data.redis.lettuce.pool.*`, needs `commons-pool2`) under the k6 spike scenario.

## Done when

- ~~A burst never produces a 503 from `/v1/check`~~ (done in Phase 4).
- `docs/benchmarks.md` records p99 for both connection setups.
