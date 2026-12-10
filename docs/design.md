# ThrottleKit: Design notes

Running notes on trade-offs: what was chosen, what was rejected, and why.
Keep each entry short. Promote anything significant to an ADR in [adr/](adr).

## Template

### <Topic>

- **Context:** what problem forced a decision
- **Options considered:** A / B / C
- **Chosen:** B
- **Why:** …
- **Consequences / what we gave up:** …

---

<!-- Add entries below as you build. Still to come:
  - Fail-open vs fail-closed defaults (Phase 4)
  - SDK local token reservation: accuracy vs latency (Phase 8)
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
  to cap concurrent Redis calls, and the per-rule failure policy. Phase 8 measures whether a single
  pipelined connection is enough, or whether a small connection pool lowers p99 under bursts.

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
