# Issues backlog

Open problems found while building Phases 0–8. Each file is self-contained: copy its title into a GitHub
issue and paste the body. Delete the file (or move it to `issues/done/`) once the GitHub issue exists.

| # | Issue | Type | Severity |
|---|---|---|---|
| 014 | [Upgrade from Spring Boot 3.5 to 4.x](014-upgrade-to-spring-boot-4.md) | Chore | Medium |
| 015 | [Enable the CI workflow](015-enable-ci-workflow.md) | Chore | Medium |
| 016 | [VS Code compiles with JDK 17 (Maven side fixed; IDE setup left)](016-ide-compiles-with-jdk-17-into-target.md) | Developer setup | Medium |
| 017 | [First check after startup is still slower than the SDK's 50 ms timeout (4-5x better; one part left)](017-first-check-after-startup-exceeds-sdk-timeout.md) | Bug (performance) | Low |
| 019 | [The limiter's management port has no authentication (aggregator part fixed)](019-aggregator-and-actuator-have-no-auth.md) | Security | Low |
| 010 | [Hot path: shared connection or a pool? (event pipelines fixed; the A/B isn't measured reliably yet)](010-redis-timeouts-under-burst.md) | Follow-up (Phase 8) | Low |

Suggested order: **015** first, so CI guards every change after that, then **014** (Spring Boot 3.5 is past its
open-source support window) and **019**.

## Already fixed: no issue needed

These came up during the phases and were fixed in the same commit. They're listed so nobody files them again.

| Phase | Bug | Fix |
|---|---|---|
| 2 | A caller who waited exactly `retryAfterMs` could still be blocked, because float noise left 0.9999999 tokens (found by jqwik) | 10⁻⁶ tolerance (`EPS`) in the Lua comparisons, design note "Float tolerance" |
| 2 | Sliding-window `retryAfter` came out as 101 ms instead of 100 ms (float noise in `ceil`) | Same `EPS` change; the test accepts 100–101 and checks that waiting `retryAfterMs` is enough |
| 2 | Wrong setup in the sliding-window example test (only 20 of 30 requests fit) | The test was wrong, not the script; corrected the test |
| 2 | Docs §19.2 claimed the sliding window stays ≤ 1.1 × limit | Corrected: ≤ limit per fixed window, ≤ 2 × limit in any window-length span |
| 3 | `last_used_at` throttling compared boxed `Long`s with `!=` (object references, not values) | Atomic `ConcurrentHashMap.compute` |
| 3 | Node B in the propagation test connected to `localhost:5432` instead of the test DB | Pass settings as command-line args; `SpringApplicationBuilder.properties()` are lowest-precedence defaults |
| 4 | Hot-path metrics built a new meter id on every decision (was issue 011) | `DecisionMetrics` caches meters per tag combination |
| 4 | A single 50 ms Redis timeout also applied to the connection handshake, so the app couldn't connect over a slightly slow network | Lettuce `TimeoutSource`: 50 ms for `EVAL`/`EVALSHA`, 1 s for everything else |
| 4 | The app couldn't start while Redis was down (pub/sub listener container failed startup) | Subscribe after startup and retry with backoff |
| 4 | `@SpringBootTest` with `server.port=0` and `management.server.port=0` serves no separate management port; metrics export is also off in tests | Real free port + `@AutoConfigureObservability` in `RedisChaosTest` |
| 5 | Generated contract types made request fields with a default (`cost`, `enabled`) required | `openapi-typescript --default-non-nullable false` |
| 5 | Node SDK claimed Node ≥ 20 but undici 8 needs ≥ 22.19 | `engines.node` raised to `>=22.19` (D21) |
| 6 | Starter reported a body-read timeout as "200 without a decision" (Spring applies the read timeout to the body and closes the stream) | Read the raw body in `exchange()`; I/O failure at/after the timeout = `TIMEOUT` |
| 6 | First protected request after each app start timed out on a cold JVM (~100 ms) and failed open | Warm-up request in an early `SmartLifecycle` phase, before the web server starts |
| 7 | Dashboard health check guessed the management port by replacing `:8080` with `:8081` (was issue 008) | `LIMITER_MANAGEMENT_URL` |
| 8 | Rate limits could be exceeded when Redis' clock went backwards: the fixed window admitted 15 in 700 ms at limit 5, the token bucket refilled tokens twice (was issue 001) | Per-key monotonic time in all four scripts; the jqwik timelines now include backwards steps; design note "Time never goes backwards for a key" |
| 8 | Key revocation was announced before the transaction committed, so a racing request could re-cache the key as valid (002) | `KeyRevocationBroadcaster` evicts and publishes after commit; `KeyRevocationTimingTest` |
| 8 | A request whose cost exceeded the limit was blocked forever with a finite retryAfter (003) | `400 cost_exceeds_limit` before Redis is called; added to the OpenAPI contract |
| 8 | Unknown ruleIds cost a Postgres query and a cache entry each (004) | `RuleCache` keeps the set of rule names; 10,000 unknown names = 1 query |
| 8 | A deleted and re-created rule inherited the old counters (005) | Redis keys use the rule's UUID. Found while testing it: a delete only scheduled a background refresh, so the old cached rule could still be served right after a re-create, so a delete now drops the entry synchronously |
| 8 | Filtering the audit log by rule name scanned the whole table (006) | Flyway V2 expression index; `AuditIndexTest` checks the plan |
| 8 | Sliding window `retryAfter` was a lower bound and usually produced a second 429 (007) | Solves the real wait; the retry property now covers the sliding window |
| 8 | Docker images had never been built (009) | All three build and run (`pnpm stack:up` path, remapped ports). Found: the dashboard's `/login` was prerendered at build time, so every image looped between `/login` and `/` (now `force-dynamic`); the pnpm download had no retry (now its own cached, retried layer) |
| 8 | Mockito self-attached as a Java agent at runtime (012) | Loaded as `-javaagent` through surefire's `argLine` |
| 8 | Prometheus always showed one limiter target down (013) | `prometheus.yml` (host apps) and `prometheus.stack.yml` (Docker apps), selected by the Compose file; 0 targets down in the stack |
| 8 | The dashboard login had no limit on guesses (018) | `LoginThrottle`: 5 failures per client and 30 in total per 15 minutes, counting guesses in flight; verified in a browser |
| 8 | Decision-event pipelines opened a new Redis connection per batch (25,477 connects in 4 minutes, ~6,000 dropped events) | Lettuce connection pool (commons-pool2); 5 connections and 0 warnings under the same load |
| 8 | Tomcat refused connections under load (accept-count 100) | `server.tomcat.accept-count: 1000` |
| 8 | The circuit breaker opened on a healthy Redis (stall, overload, cold JVM) and degraded up to 100% of checks | ADR 0003: bulkhead outside the breaker, time-based window, no slow-call rule, warm-up |
| 8 | A 20 MB request body was parsed in full before validation rejected it | 64 KiB limit (`413 payload_too_large`) |
