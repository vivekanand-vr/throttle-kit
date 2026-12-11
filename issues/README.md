# Issues backlog

Open problems found while building Phases 0–3. Each file is self-contained: copy its title into a GitHub
issue and paste the body. Delete the file (or move it to `issues/done/`) once the GitHub issue exists.

| # | Issue | Type | Severity |
|---|---|---|---|
| 001 | [Rate limits can be exceeded when Redis' clock goes backwards](001-clock-going-backwards-over-admits.md) | Bug | **High** |
| 002 | [Key revocation is announced before the transaction commits](002-key-revocation-announced-before-commit.md) | Bug | Medium |
| 003 | [A request whose cost exceeds the limit is blocked forever](003-cost-larger-than-capacity-is-never-admitted.md) | Bug | Medium |
| 017 | [The limiter's first check after startup takes longer than the SDK's 50 ms timeout](017-first-check-after-startup-exceeds-sdk-timeout.md) | Bug (performance) | Medium |
| 009 | [Docker images have never been built or run](009-docker-images-never-built.md) | Chore | Medium |
| 014 | [Upgrade from Spring Boot 3.5 to 4.x](014-upgrade-to-spring-boot-4.md) | Chore | Medium |
| 015 | [Enable the CI workflow](015-enable-ci-workflow.md) | Chore | Medium |
| 016 | [VS Code compiles with JDK 17 into Maven's `target/classes`](016-ide-compiles-with-jdk-17-into-target.md) | Developer setup | **High** |
| 004 | [Unknown ruleIds can fill the rule cache](004-unknown-rule-ids-can-fill-the-rule-cache.md) | Robustness | Low |
| 005 | [Deleting and re-creating a rule reuses the old counters](005-recreated-rule-reuses-old-counters.md) | Bug | Low |
| 006 | [Filtering the audit log by rule can't use an index](006-audit-filter-cannot-use-index.md) | Performance | Low |
| 007 | [Sliding window: retryAfter is sometimes too short](007-sliding-window-retry-after-can-be-too-short.md) | Bug | Low |
| 010 | [Redis timeouts under a burst: measure pool vs. single connection](010-redis-timeouts-under-burst.md) | Follow-up (Phase 8) | Low |
| 012 | [Mockito "dynamic agent loading" warning](012-mockito-dynamic-agent-warning.md) | Chore | Low |
| 013 | [Prometheus always shows one limiter target as down](013-prometheus-scrape-target-always-down.md) | Chore | Low |

Suggested order: **001** first (it breaks the core promise), then **002** and **003**, then **015** so CI
guards every fix after that.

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
