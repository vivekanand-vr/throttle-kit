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
