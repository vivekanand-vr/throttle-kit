# The limiter's first check after startup is still slower than the SDK's 50 ms timeout

**Type:** Bug (performance) · **Severity:** Low (was Medium) · **Area:** `apps/limiter-service` start-up, Node SDK default `timeoutMs`
**Labels:** `bug`, `performance`, `startup`

## Status: mostly fixed in Phase 8, one part left

Right after the limiter starts, the first `/v1/check` used to take 190-240 ms. With the Node SDK's default
`timeoutMs: 50` that request failed open: it got through without rate-limit headers, and ThrottleKit still
counted it.

**Fixed:** `RedisWarmUp` (2,000 script calls) and `StartupWarmUp` run before the node reports ready. The second
one preloads all rules, warms the Postgres key lookup, and sends 300 real HTTP requests to its own port with a
throwaway in-memory key and an unknown rule (a 404: no counter, metric or event is touched). Spring Boot flips
`/actuator/health/readiness` to UP only after it has finished, so an orchestrator that waits for readiness sends no
traffic to a cold node.

**Measured** (limiter in Docker, first request from a fresh Node client over a new connection, 8 restarts):
first check **median 48 ms, max 73 ms, 2 of 8 over 50 ms**; the second check 11-15 ms. Before: 190-240 ms, every run.
Breakdown before the fix: the first *authenticated* request took 146-258 ms (Postgres key lookup, class loading,
JSON, controller); the Redis part was only 20-45 ms.

## What's still wrong

The first real decision still runs a few cold paths that the warm-up can't touch without side effects:
creating the per-rule metrics, the event publisher, and serialising an allowed decision. That's the remaining
~30 ms over the steady 12 ms.

## Suggested fix

- Warm `DecisionService` with a synthetic rule that exists only in memory, and remove its meters afterwards; or
- SDK side: a longer timeout for the very first check of a client (e.g. 250 ms), since a new connection is also slower.

## Done when

- The first `/v1/check` after readiness answers within 50 ms in at least 95% of restarts (measure with `first-check`
  style restarts, as above).
