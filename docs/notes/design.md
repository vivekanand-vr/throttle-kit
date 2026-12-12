# ThrottleKit: Design notes

Running notes on trade-offs: what was chosen, what was rejected, and why.
Keep each entry short.

## Template

### <Topic>

- **Context:** what problem forced a decision
- **Options considered:** A / B / C
- **Chosen:** B
- **Why:** …
- **Consequences / what we gave up:** …

---

<!-- Add entries below as you build. Still to come:
  - SDK local token reservation: accuracy vs latency (the experiment script exists, see benchmarks.md §12)
-->

### Atomicity: check-then-act vs one atomic script

- **Context:** A limiter must read a counter, decide, and write, without another request slipping
  in between. Phase 1 built the obvious version on purpose (`NaiveFixedWindowLimiter`: `GET`, compare
  in Java, `INCR`) to measure how wrong it is.
- **Evidence** (`NaiveLimiterRaceTest`, Redis 7 in Testcontainers, JDK 21 virtual threads, one shared
  Lettuce connection):

  | Run | Requests | Limit | Admitted | Over limit |
  |---|---|---|---|---|
  | 1 | 1,000 | 100 | 490 | 4.9× |
  | 2 | 1,000 | 100 | 510 | 5.1× |
  | 3 | 1,000 | 100 | 636 | 6.4× |
  | 4 | 1,000 | 100 | 549 | 5.5× |

  A second test removes the timing luck: with limit 1, it holds two callers between their `GET` and
  `INCR`. Both read `0` and both are admitted, every time.
- **Options considered:**
  - **`GET` then `INCR`** (naive): broken, as shown above.
  - **`INCR` first, then compare the returned value:** correct for a fixed window, because `INCR` is
    atomic and returns the new count. But it also counts rejected requests, and it can't express token
    bucket or sliding window, which need to read several values and do arithmetic before writing.
  - **`WATCH` / `MULTI` / `EXEC`** (optimistic transaction): correct, but under contention most
    transactions abort and retry, so latency grows exactly when traffic is heaviest.
  - **Lua script (`EVALSHA`):** Redis runs one script at a time, so read, decide and write happen as
    one step, in one round trip, for any algorithm.
- **Chosen:** Lua scripts for all four algorithms (Phase 2).
- **Consequences / what we gave up:** Logic lives in Lua as well as Java, so the scripts need their own
  tests (Phase 2 runs the same 1,000-request burst against each script and expects exactly 100). Scripts
  must stay short, because a slow script blocks every other Redis client while it runs.
- **Also fixed by moving to Lua:** the naive limiter takes its window from the application's clock
  (skew between nodes) and sends `INCR` and `EXPIRE` as two commands (a crash between them leaves a key
  with no TTL). The scripts use Redis `TIME` and set the TTL in the same atomic step.
- **Phase 2 result** (`AtomicAlgorithmsRaceTest`): the same 1,000-request burst admits **exactly 100**
  for all four Lua algorithms, every run. In the same runs, the naive limiter admitted anywhere from
  490 to 1,000.

### Float tolerance in the Lua scripts

- **Context:** The bucket and sliding-window scripts do floating-point maths (refill, drain, weighting).
  A jqwik property, "if blocked, retrying after exactly `retryAfterMs` succeeds", failed for the token
  bucket. `retryAfter` was 292 ms, but at +292 ms the refill came to something like 0.9999999999 tokens,
  so the request was still rejected.
- **Options considered:**
  - **Round `retryAfter` up by an extra 1 ms** (`floor + 1`): fixes the symptom, but turns an exact
    1,000 ms into 1,001 ms, which the `Retry-After` header (whole seconds) then reports as 2 s.
  - **Integer arithmetic** (store tokens × 10⁶): exact, but makes every script harder to read and
    still needs rounding on refill.
  - **Compare with a tolerance:** admit when `tokens + EPS ≥ cost` (and the equivalents), `EPS = 10⁻⁶`.
- **Chosen:** the tolerance. `retryAfter` stays the exact ceiling, so the header stays honest, and
  rounding can no longer block a request that fits.
- **Consequences:** a request can be admitted up to 10⁻⁶ of a unit early, which is microseconds of time.
  The property tests' bucket bound allows for it (`+ 1e-5`). The fixed window uses whole numbers only,
  so it needs no tolerance.

### Redis command timeout vs. bursts on one connection

- **Context:** The first run of the 1,000-request burst against the Lua scripts failed with
  `Redis command timed out`. All 1,000 `EVALSHA` calls were queued at once on Lettuce's single shared
  connection, and the ones at the back waited longer than the configured 200 ms, especially while the JVM
  was still cold.
- **Decision for now:** the algorithm test slice uses a 5 s timeout, because it tests atomicity, not latency.
- **Follow-up:** this is the failure mode Phase 4 deals with: the 50 ms Resilience4j timeout, a bulkhead
  to cap concurrent Redis calls, and the per-rule failure policy. Phase 8 measured it: one shared connection
  is enough, and a pool of 32 was clearly worse (see "Redis connections" at the end of this file and
  benchmarks.md §8).

### Rule cache: refresh, don't expire

- **Context:** The doc first said cached rules "expire after 60 s" as a backstop for missed pub/sub
  messages. But an expired entry has to be reloaded from Postgres *on the request thread*, and if Postgres
  is down at that moment the check fails. That breaks the rule that the data plane must keep working
  without the control plane.
- **Options considered:** `expireAfterWrite(60s)` / `refreshAfterWrite(60s)` / no TTL, pub/sub only.
- **Chosen:** `refreshAfterWrite(60s)` plus `expireAfterAccess(1h)` for rules nobody uses any more.
  A refresh runs in the background while the old value keeps being served; a failed refresh keeps the old
  value. `rules.updated` also triggers a background refresh, never a blocking reload.
- **Also:** unknown names are cached as "not found", so bogus ruleIds can't send every check to Postgres.
  Creating a rule publishes `rules.updated`, which replaces the cached miss on every node.
- **Consequences:** a node that misses a message serves the old rule for up to ~60 s, and during a long
  Postgres outage it serves the last known rules indefinitely. Both are the intended trade-off.
  Measured propagation with pub/sub working: 38–62 ms between two nodes.

### Announcing changes after commit

- **Context:** A node that receives `rules.updated` reloads from Postgres. If the message went out before
  the transaction committed, the reload could read the *old* row and cache it as current.
- **Chosen:** `RuleService` raises a `RuleChangedEvent` inside the transaction, and a
  `@TransactionalEventListener` (after commit) refreshes the local cache and publishes to Redis. The local
  refresh comes first, so the node that made the change is consistent even if Redis pub/sub is down.
- **Consequences:** if Redis is down when publishing, the other nodes catch up on their next 60 s refresh.

### Service-key auth without Spring Security

- **Context:** There are two scopes (`CHECK`, `ADMIN`), one header, and a hot path where every
  microsecond counts.
- **Chosen:** one `OncePerRequestFilter` plus a Caffeine cache of SHA-256 key hash → key. Revocation is
  announced on `keys.revoked`, so it applies everywhere at once; the 60 s cache TTL is only the backstop.
- **Rejected for now:** Spring Security. It's the right tool once the dashboard gets real user accounts
  (OIDC, docs §23), but for bearer service keys it adds a filter chain and configuration without adding
  protection.
- **Consequences:** `last_used_at` is written at most once a minute per key, on a virtual thread, so busy
  keys don't turn every check into a database write.

### Failure policy: what a check does when Redis can't answer

- **Context:** Redis is the only thing on the data plane that can fail. Each rule says what should happen
  then (`FAIL_OPEN` or `FAIL_CLOSED`), and Redis must not be hammered while it's sick.
- **Chosen:**
  - `RedisGuard` wraps each hot-path call in a Resilience4j circuit breaker around a bulkhead. Every
    failure becomes `RedisUnavailableException` with a reason (`timeout`, `error`, `circuit_open`,
    `bulkhead_full`). Programming errors pass through untouched and don't trip the breaker.
  - `FAIL_OPEN` uses a per-node token bucket at `limit ÷ node-count`, for every algorithm. It's the simplest
    algorithm that bounds both burst and rate. `FAIL_CLOSED` blocks with `retryAfterMs = 1000`.
    Both set `degraded: true`.
  - The timeout is Lettuce's own, not Resilience4j's TimeLimiter: the TimeLimiter needs a future, so every
    check would pay for an extra thread hop.
- **Found by the chaos test** (none of these were visible in unit tests):
  - One 50 ms `spring.data.redis.timeout` also applies to the connection *handshake*, so the app couldn't
    even connect through Toxiproxy. Fix: a Lettuce `TimeoutSource` that gives 50 ms to `EVAL`/`EVALSHA`
    only, while everything else keeps 1 s.
  - The Spring-managed pub/sub listener container failed **startup** when Redis was down. Fix: start it
    after the app is ready, and retry in the background (0.5 s → 30 s backoff).
  - Lettuce queues commands while disconnected by default. Switched to `REJECT_COMMANDS`, so checks fail
    immediately and the breaker opens fast.
- **Consequences:** during an outage, `FAIL_OPEN` limits are per node, so N nodes allow up to the full
  limit only if traffic is spread evenly; uneven load balancing lets some identities through a little more.
  Recovery took 1.1–3.3 s after Redis returned: Lettuce's reconnect backoff plus the breaker's half-open probe.

### Health: an open circuit is "degraded", not "down"

- **Context:** Resilience4j's health indicator turns `/actuator/health` DOWN when the circuit is open.
  Orchestrators restart pods that report DOWN, which during a Redis outage restarts healthy pods that are
  answering checks via the failure policy.
- **Chosen:** `allow-health-indicator-to-fail: false`: the circuit state stays visible in the health
  details and in `resilience4j_circuitbreaker_state`, but never fails health.
- **Follow-up:** Spring Data Redis' own health indicator still reports DOWN while Redis is down. Before
  running in Kubernetes, exclude it from the liveness group (readiness is a separate decision).

### Node SDK: what counts as an error

- **Context:** The SDK sits on the caller's hot path. It must never make the caller's API less available
  than ThrottleKit itself, and it must never hide misconfiguration silently.
- **Chosen:**
  - A blocked request is a *decision*, not an error. `ThrottleKitClient.check()` throws only when no
    decision was made (`timeout`, `network`, `http`, `invalid_response`).
  - All of those go through the SDK's `onError` (fail-open by default), **including** ThrottleKit answering
    with an error such as `rule_not_found` or `unauthorized`. Failing closed on a typo would take an API
    down; failing open silently would hide the typo. So the cause always goes to `onLimiterError`
    (default: `console.warn`, at most once per 10 s).
  - `rule_disabled` is the exception: allow, no warning. Disabling a rule is a deliberate operator action.
  - Identities ThrottleKit would reject are hashed to `h:<sha256>`, so a header value can't turn into a 400
    and, through `onError`, into silently unlimited traffic.
  - No retries, no in-process caching of decisions.
- **Consequences:** with fail-open, a misconfigured rule name means no rate limiting until someone reads
  the warning. That's the documented trade; teams that prefer the opposite set `onError: "fail-closed"`.

### Spring Boot starter: same semantics as the Node SDK, plus a warm-up

- **Context:** Apps in different languages calling the same ThrottleKit should behave the same, so
  operators can reason about one set of rules: what's an error, what fails open, how identities map to buckets.
- **Chosen:** the starter mirrors the Node SDK exactly: the same error kinds, `rule_disabled` = allow,
  `on-error` covering both "unreachable" and "answering with an error", and the same `h:<sha256>` identity
  hashing (checked byte-for-byte, including Unicode). Its 429/503 advice runs at highest precedence so an app's
  catch-all `@ExceptionHandler(Exception.class)` can't turn a 429 into a 500.
- **Found during the end-to-end test, fixed:**
  - Spring's JDK `HttpClient` integration applies the read timeout to the *body* as well, closing the stream
    when it fires. The first version swallowed that I/O error as "not JSON" and reported a timeout as an
    invalid response. Now the raw body is read inside `exchange()`, and an I/O failure at or past the
    timeout is classified as `TIMEOUT`.
  - On a freshly started JVM the first call took ~100 ms (class loading, new connection), so the first
    protected request after every restart failed open. The starter now sends one throwaway check during
    startup in an early `SmartLifecycle` phase, *before* the embedded web server starts, so no request can
    arrive cold. That costs ~100 ms of startup time.
- **Not done here:** the limiter's own cold start (issue 017) is a separate, server-side problem.

### Time never goes backwards for a key (issue 001)

- **Context:** every script trusts `now` (Redis `TIME`) to only move forward. It can step back: failover to a
  replica with a slower clock, an NTP correction. Measured before the fix: the token bucket admitted 10 more
  requests at the same instant, and the fixed window admitted 15 in 700 ms at limit 5.
- **Options considered:** (a) ignore it, Redis clocks are usually fine; (b) reject checks when the clock
  steps back; (c) make each key's time monotonic inside the script.
- **Chosen:** (c). A bucket uses `max(now, stored ts)`; a window older than the stored one counts as the
  stored one. It costs a comparison, needs no extra field, and the answer is always the safe one.
- **Why not (b):** a rate limiter that starts failing checks during a failover makes the outage worse.
- **Consequences / what we gave up:** after a step back a key's counters pause until the clock catches up
  (no refill, no new window), so that key under-admits for the length of the step. A clock that jumps days back
  would freeze keys until their TTL (2 × window) expires them. The property tests now include timelines with
  backwards steps and check the bounds against the latest time seen. (The leaky bucket was already
  consistent: its level is linear in time, so a step back and forward cancels out. It gets the same clamp so all
  four behave alike.)

### `retryAfterMs` is the real wait, not a lower bound (issue 007)

- **Context:** when the sliding window's current window alone was full, the script answered "until the next
  window starts". But then the full window becomes `prev` with weight ~1, so the caller was blocked again.
- **Chosen:** solve `cur × (1 − t / window) + cost ≤ limit` for `t` in the next window and add the time until
  that window starts. The jqwik retry property ("waiting exactly `retryAfterMs` succeeds") now covers the
  sliding window too, as for the other three algorithms.
- **Consequences:** a full window with limit 100 and 10 s elapsed now answers 50.6 s instead of 50 s.

### A cost that can never fit is a 400, not an endless 429 (issue 003)

- **Context:** `cost` is 1–1000, but a rule may allow 10. A cost of 50 was blocked forever, with a finite
  `retryAfterMs`, so a client honouring `Retry-After` retried forever.
- **Chosen:** `DecisionService` compares `cost` with the effective limit (after overrides: the limit for the
  window algorithms, the capacity for the buckets) before calling Redis: `400 cost_exceeds_limit`, naming the
  maximum. In Java, so the scripts stay simple and Redis isn't called.
- **Consequences:** an SDK treats the 400 like any error response (the rule's `onError` policy applies), which is
  right: the caller's request is wrong, and no policy would make it fit.

### Redis keys use the rule's UUID, not its name (issue 005)

- **Context:** deleting a rule left its counters in Redis until their TTL (up to 2 × window). A rule created
  again with the same name and algorithm picked them up, so identities blocked under the old rule started out
  blocked under the new one.
- **Options considered:** a per-rule "generation" counter; deleting the old keys on `DELETE` (needs a SCAN
  over every identity); the UUID in the key.
- **Chosen:** the UUID. A re-created rule has a new UUID, so it has fresh counters, with no extra state and no
  scan. `EffectiveLimit` gained a `keyScope` for it; the simulator and the tests keep using the name.
- **Consequences:** keys are 24 bytes longer (`rl:{<uuid>:<identity>}:<algo>`), and the first deploy of this
  version starts every rule with fresh counters (old keys expire on their own). The key format in §10.3 and D3
  changed.

### Rule lookups: a name set instead of caching "not found" (issue 004)

- **Context:** each distinct unknown `ruleId` was one Postgres query and one cache entry (max 10,000). A
  `CHECK` key sending random ruleIds was a steady stream of queries.
- **Chosen:** `RuleCache` keeps the set of existing rule names (one query, refreshed every `cache-ttl` and
  reloaded on any rule-change message). A name that isn't in it is "not found" from memory. 10,000 distinct
  unknown names now cost one query in total (`RuleCacheTest`).
- **Consequences:** a change message invalidates the set and the next check reloads it synchronously, so a
  check right after "create rule" never sees a stale 404. If Postgres is unreachable and the set was never
  loaded, lookups fall back to one query per name, as before.

### Key revocation is announced after commit (issue 002)

- **Context:** `revoke()` evicted the key and published `keys.revoked` *inside* the transaction. A request
  arriving before the commit reloaded the key from Postgres (not revoked yet) and cached it as valid for up to
  60 s, on every node.
- **Chosen:** the same pattern as rule changes: the transaction publishes a `KeyRevokedEvent`, and
  `KeyRevocationBroadcaster` (`@TransactionalEventListener`, after commit) evicts and publishes.
  `KeyRevocationTimingTest` sends the "other node's" request between the revoke and the commit.

### The audit log filters on an expression index (issue 006)

- **Context:** `GET /v1/audit?ruleId=<name>` filters on `diff ->> 'rule'` (by name, so history survives a delete),
  which no index served.
- **Chosen:** Flyway V2: `(diff ->> 'rule'), at DESC, id DESC`, in the query's own sort order.
  `AuditIndexTest` checks the plan (with sequential scans disabled, because a 50-row table is always scanned).

### Maven rebuilds classes from scratch (issue 016, build side)

- **Context:** the IDE's Java extension, on an older JDK, writes class files into `target/classes`. They are
  newer than the sources, so Maven kept them: once that hid a compile error, once it stalled a run for 32 minutes.
- **Chosen:** `maven-clean-plugin` deletes `target/classes` and `target/test-classes` at `initialize`. Every build
  is a clean build for the classes, for a few seconds of recompiling (`-Dmaven.clean.skip=true` skips it).
  Verified by planting a corrupted class: 15 tests failed with `ClassFormatError` without it, passed with it.
- **Not fixed:** the IDE still shows errors for Java 21 APIs until JDK 21 is installed and configured (issue 016).

### Login guesses and the aggregator API (issues 018, 019)

- **Dashboard login:** an in-process limiter (5 failures per client and 30 in total per 15 minutes, counting
  guesses still in flight). ThrottleKit itself would be the neat choice, but it would make the login depend on
  a rule existing in the service it protects. Limits: one dashboard instance, and an attacker can lock the
  admin out for one window.
- **Aggregator:** an optional bearer token (`AGGREGATOR_TOKEN`) on `/stats/*` and `/stream`, the endpoints that
  show rule names and identities. `/health` and `/metrics` stay open (probes, Prometheus). The management
  port 8081 still has no auth; both are meant to be internal, which the Compose files now enforce by publishing
  ports on 127.0.0.1 only.

### Warm the whole request path before reporting ready (issue 017)

- **Context:** the first authenticated `/v1/check` after a start took 190-240 ms, against the SDK's 50 ms timeout, so
  the first checks of every deploy failed open. Measured breakdown: the first request with a valid key cost
  146-258 ms (Postgres key lookup, class loading, JSON, controller); the Redis call itself only 20-45 ms. The Redis
  warm-up added earlier therefore didn't fix it.
- **Chosen:** `StartupWarmUp`, an `ApplicationRunner`: it runs after the web server starts and *before* Spring Boot
  flips the readiness probe to UP. It (1) preloads every rule, (2) registers a throwaway key that exists only in this
  process's memory and sends 300 real HTTP requests to its own port for a rule name that doesn't exist (a 404: through
  Tomcat, the filters, key lookup, JSON parsing, validation and the controller; no counter, metric or event), and
  (3) runs the real decision path (`DecisionService.warmUp`) on throwaway in-memory rules, one per algorithm: override
  resolution, the guarded Redis script, metrics. That last step publishes no decision event and removes its meters
  again (`DecisionMetrics.forget`), so nothing shows up in dashboards or Prometheus.
- **Result** (limiter jar on the host, first request from a fresh Node client over a new connection, 10 starts): first
  check median **20 ms**, max 26 ms, **0 of 10 over 50 ms**; the second check 6-9 ms. Before: 190-240 ms, every time.
  Behind Docker Desktop's port forwarding the same measurement reads ~28 ms higher (median 48 ms with only steps 1-2).
- **Consequences:** start-up takes ~1 s longer. A load balancer that checks readiness no longer sends a cold node traffic.
  The four Redis keys of the throwaway rules expire with their 60 s window.

### What building the Docker images found (issue 009)

- The dashboard's `/login` page read `DASHBOARD_PASSWORD`, which only exists at runtime, but used no request-time API,
  so Next.js prerendered it at build time (password unset). Every production image redirected `/login` to `/` and
  `/` back to `/login`: a redirect loop that `next dev` and a build with the variable set never showed.
  Fixed with `dynamic = "force-dynamic"`.
- The Node images downloaded pnpm through Corepack in the same layer as the install, with no retry. Docker Desktop's
  build network intermittently fails TLS connections (`ERR_SSL_WRONG_VERSION_NUMBER`, `ETIMEDOUT`): three of four
  parallel compose builds failed on it. pnpm is now its own cached layer with up to five attempts.
- Compiling inside the image also caught a compile error in code that had only been checked in an IDE.

### Redis connections: event pipelines pooled, hot path A/B still open (issue 010)

- **Chosen:** the decision-event pipelines borrow from a small Lettuce pool (commons-pool2) instead of opening a
  connection per batch (25,477 connects in 4 minutes before; 5 connections after). The hot path keeps one shared,
  multiplexed connection; `throttlekit.redis.share-connection=false` switches it to pooled connections.
- **Measured** (10,000 checks/s for 30 s, three alternating runs per setup, Redis 7 in Docker Desktop, after a clean
  noise check: 48,531 serial pings, 1 over 10 ms): shared connection p99 27, 359 and 25 ms with 0%, 11% and 0% degraded
  (4 Redis connections); pool of 32 p99 1.21 s, 297 and 273 ms with 73%, 48% and 46% degraded (41 connections). Two
  earlier attempts were unusable because the host was stalling, and one because Redis had been shut down underneath it.
- **Chosen:** keep the shared connection. Commons-pool2 borrow/return per command plus ten times the connections cost
  more than the head-of-line waiting they were meant to avoid. The switch stays for anyone who wants to measure on
  their own hardware.

### The management port can require a token (issue 019)

- **Context:** the limiter's port 8081 (Prometheus metrics, circuit state) had no authentication; "internal" was only a
  convention, enforced by nothing outside the Compose files (which publish on 127.0.0.1 only).
- **Chosen:** `TK_MANAGEMENT_TOKEN`, checked by a filter that exists only in the *management* context, so the decision API
  on the main port is untouched. Health probes stay open (an orchestrator can't send a header), everything else under
  `/actuator` needs the bearer token, and Prometheus sends it. Empty by default so local development needs no setup. The
  aggregator got the same treatment for `/stats/*` and `/stream` (`AGGREGATOR_TOKEN`).
- **Found while testing:** `@ConditionalOnProperty` treats an empty value as "set", and `application.yml` declares the
  property as `${TK_MANAGEMENT_TOKEN:}`, so the filter switched itself on with an empty token and locked the actuator
  out (the chaos test caught it). The condition is now an expression: set *and* non-empty.
- **Not done:** Kubernetes NetworkPolicies, because the repo has no manifests or chart yet.

### The circuit breaker judges Redis, not the node

- **Context:** Phase 4 put every Redis call behind a Resilience4j breaker with the bulkhead *inside* it, a count-based window of the last 100 calls and a slow-call rule (over 50 ms counts as a failure). The chaos test passed, but Phase 8 load tests showed the breaker also opening on a **healthy** Redis, each time sending 5 s of traffic to the failure policy: a 1 s stall at 5k checks/s filled the 100-call window in 20 ms (about 25,000 degraded checks for about 300 real timeouts); load at 2-3x capacity counted a full bulkhead as a Redis failure (about 100% degraded while Redis kept serving 7-8k/s); and a fresh node's first seconds had 238 of 362 calls over 50 ms from class loading and JIT, not Redis (about 10,000 degraded checks).
- **Chosen:** the breaker records only what Redis does. (1) The bulkhead sits **outside** the breaker, so overload sheds to the failure policy without being recorded. (2) **No slow-call rule**: every script call has a 50 ms Lettuce timeout that already counts as a failure, so anything slower that did not time out was waiting in the JVM. (3) A **time-based 5 s window** (at least 100 calls), so it means the same at 500 and 15,000 checks/s. (4) **Warm-up** of 2,000 script calls outside the breaker before the web server opens its port.
- **Measured** (same machine, [benchmarks.md](benchmarks.md)): a 1 s stall degrades about 6,500 checks instead of about 25,400; at 15k checks/s 5% are degraded instead of 81%; a fresh node degrades 1-5 checks instead of about 10,000.
- **Cost:** a real outage opens the circuit 3-5 s after Redis stops answering instead of within a few dozen calls; until then each check waits up to 50 ms and then gets the failure policy, so callers still get an answer. The circuit closes about 4 s after Redis is back. After `docker pause` it opened once more, because the paused Redis answered the backlog of commands waiting on its socket (half the next ~2,800 calls timed out); a crashed Redis drops its connections and has no backlog. During a short stall callers wait out the 50 ms timeout (p99 about 8 ms to about 110 ms in the 1 s stall test). Every state change is logged with the failure rate and call counts.

### Spring Boot 4.2

- **Context:** v1 started on Spring Boot 3.5.16 to match the original guide. 3.5 is past its open-source support window, Boot 4.2.0 is released and `resilience4j-spring-boot4` 2.4.0 exists. The test suite (150 tests in `limiter-service`, 23 in the starter, with real Redis, Postgres and Toxiproxy) made the move checkable.
- **Chosen:** every Java module moves to 4.2.0 in one change that contains nothing else.

| Area | 3.5 | 4.2 |
|---|---|---|
| JSON | Jackson 2 (`com.fasterxml.jackson.databind`, `.core`) | Jackson 3 (`tools.jackson.databind`, `.core`); annotations keep the old package; `JacksonException` is unchecked |
| Resilience4j | `resilience4j-spring-boot3` | `resilience4j-spring-boot4` (same 2.4.0) |
| Starters | `starter-web`, `starter-aop` | `starter-webmvc`, `starter-aspectj` |
| Flyway | `flyway-core` runs migrations | auto-configuration moved to **`spring-boot-starter-flyway`** |
| Redis config classes | `boot.autoconfigure.data.redis.RedisProperties` | `boot.data.redis.autoconfigure.DataRedisProperties` |
| Test slices | `@DataRedisTest`, `@AutoConfigureObservability` in `spring-boot-test-autoconfigure` | `spring-boot-starter-data-redis-test`, `spring-boot-starter-micrometer-metrics-test` (`@AutoConfigureMetrics`) |
| Web server API | `boot.web.context.WebServerApplicationContext` | `boot.web.server.context.WebServerApplicationContext` |
| Testcontainers | 1.x (`junit-jupiter`, `postgresql`, `toxiproxy`) | 2.x (`testcontainers-*`, `org.testcontainers.postgresql.PostgreSQLContainer`) |
| Validation | `@Valid List<X>` | write `List<@Valid X>` |

- **The trap to remember:** with only `flyway-core` nothing fails at startup: migrations just don't run, and the first query fails with "relation does not exist". Any future module that uses a database needs the starter.
- **Verified:** both modules' tests, the packaged jar against real Redis and Postgres (limit 3 gives allow/allow/allow/block/block, unknown JSON fields rejected, management token, unchanged metric names, no warnings), and the Docker image build. The SDKs, aggregator and dashboard are unaffected: the HTTP contract did not change.
