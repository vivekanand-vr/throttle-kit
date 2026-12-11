# 0003. The circuit breaker judges Redis, not the node it runs on

- **Status:** Accepted
- **Date:** 2026-12-11

## Context

Phase 4 put every hot-path Redis call behind a Resilience4j circuit breaker and bulkhead
(docs/PRODUCT.md §14.2), with the bulkhead *inside* the breaker, a count-based window of the last 100 calls,
and a slow-call rule (calls over 50 ms count as failures). The chaos test passed: a dead Redis opened the
circuit and the failure policy answered.

The Phase 8 load tests found that the breaker also opened when Redis was **healthy**, and each time it
sent 5 s of traffic to the failure policy (`degraded: true`, local fallback limits):

| What happened | Why the breaker opened | Cost |
|---|---|---|
| A 1 s Redis stall at 5k checks/s | 100 calls is only 20 ms of traffic at that rate, so one stall filled the whole window with failures | ~25,000 degraded checks for ~300 that actually timed out |
| Load at 2-3x capacity (spike) | A full bulkhead counted as a Redis failure | ~100% of checks degraded for the whole spike, although Redis kept serving ~7-8k/s |
| A node's first seconds after startup | 238 of 362 calls took over 50 ms **without timing out**: class loading and JIT delayed the virtual threads, not Redis | ~10,000 degraded checks on every fresh node |

## Decision

The breaker only records what Redis does:

1. **Bulkhead outside the breaker.** A full bulkhead sheds the excess to the failure policy without being
   recorded. Overload is the node's problem, not Redis'.
2. **No slow-call rule.** Every script call already has a 50 ms Lettuce timeout, and a timeout counts as a
   failure, so a slow Redis is caught there. Anything slower than 50 ms that did *not* time out was waiting
   in the JVM.
3. **Time-based window of 5 s** (at least 100 calls) instead of the last 100 calls, so the window means the
   same thing at 500 and at 15,000 checks/s.
4. **Warm-up before traffic:** 2,000 script calls outside the breaker before the web server opens its port.

## Consequences

- Measured on the same machine (docs/benchmarks.md): a 1 s stall degrades ~6,500 checks instead of ~25,400;
  at 15k checks/s, 5% are degraded instead of 81%; a fresh node degrades 1-5 checks instead of ~10,000.
- A real outage still opens the circuit, a little later: 3-5 s after Redis stops answering instead of
  within a few dozen calls. Until then each check waits up to 50 ms for its timeout and then uses the
  failure policy, so callers still get an answer. The circuit closes ~4 s after Redis is back. With
  `docker pause` it then opened once more: the paused Redis still had the commands sent during the pause
  waiting on its socket, and answering that backlog made half the next ~2,800 calls time out. A crashed
  Redis drops its connections, so it has no such backlog.
- During a short stall callers wait out the 50 ms timeout instead of failing fast: p99 rose from ~8 ms to
  ~110 ms in the 1 s stall test. That is the price of not degrading 5 s of traffic.
- Every state change is logged with the failure rate and call counts, so "the circuit opened" always says why.
