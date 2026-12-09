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
