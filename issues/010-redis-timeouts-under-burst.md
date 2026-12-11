# Hot path: one shared Redis connection or a pool? Not measured reliably yet

**Type:** Follow-up (Phase 8) · **Severity:** Low · **Area:** Redis client configuration, resilience
**Labels:** `performance`, `resilience`

## History

In Phase 2, firing 1,000 `EVALSHA` calls at once made many of them fail with `Redis command timed out`: all calls
share one Lettuce connection. Phase 4 made that harmless (50 ms script timeout, circuit breaker, bulkhead,
per-rule failure policy). Phase 8 found and fixed the *other* connection problem: the decision-event pipelines opened a
new TCP connection per batch (25,477 connects in 4 minutes); they now borrow from a small Lettuce pool.

## What's still open

Whether the **hot path** (the `EVALSHA` checks) is faster with one multiplexed connection (today's default) or with
pooled connections. The switch exists: `throttlekit.redis.share-connection` (default `true`; `false` borrows a pooled
connection per command, sized by `spring.data.redis.lettuce.pool.*`).

I tried an A/B at 10,000 checks/s on the development machine (Windows 11, 22 threads, Redis 7 in Docker Desktop) and
could not get a usable answer. The one clean run (shared connection) gave median 3.8 ms, p99 47 ms, 0 degraded, 4 Redis
connections. Every later run, for both setups, was swamped by the host: median 70-95 ms with 50-90% of checks degraded
(the same stalls happened with no limiter changes involved, and cleared on their own). Pooled runs used 41 connections.
Nothing can be concluded from that.

## Suggested fix

Repeat on a quiet machine, or better a Linux host with Redis on the same network: 5 alternating runs of each setup at
the same rate (k6 `deploy/k6/steady.js`, `RATE=10000`), comparing p99 and the share of degraded decisions, and write
the numbers into `docs/benchmarks.md`. Keep the default (shared) unless the pool is clearly better.

## Done when

- `docs/benchmarks.md` records p99 for both connection setups, from at least 5 alternating runs each.
