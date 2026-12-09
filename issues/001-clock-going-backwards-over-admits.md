# Rate limits can be exceeded when Redis' clock goes backwards

**Type:** Bug · **Severity:** High · **Area:** `apps/limiter-service/src/main/resources/lua/*.lua`
**Labels:** `bug`, `correctness`, `lua`

## What's wrong

Every script trusts `now` (from Redis `TIME`) to only move forward. It can move backwards: after a Redis
failover to a replica whose clock is a little behind, after an NTP correction, or when the simulator passes
times out of order. Each algorithm then miscounts:

| Script | What happens when `now` jumps back |
|---|---|
| `fixed_window.lua` | Stored `win` ≠ current window, so `count` resets to 0. A full new limit is admitted, and again when the clock catches up. **Measured: 15 admitted in 700 ms with a limit of 5.** |
| `token_bucket.lua` | `elapsed = max(0, now - ts)` gives 0, but then `HSET ts = now` stores the **older** time. The next request computes refill from that older time and gets tokens it already had. |
| `leaky_bucket.lua` | `now - ts` is negative, so `level - (negative × rate)` makes the level **rise** (blocks wrongly). Then `ts = now` is stored, and the bucket later drains twice for the same period (admits wrongly). |
| `sliding_window.lua` | `w < win` matches none of the `if/elseif` branches, so counts from a later window are used, and `HSET win = w` overwrites the window index with an older one. |

## How to reproduce

Use `checkAt` with a time that goes backwards, for example in `TokenBucketAlgorithmTest`:

```java
EffectiveLimit l = limit(Algorithm.TOKEN_BUCKET, 10, 10);      // capacity 10, 1 token/s
send(l, id, 10, T0 + 10_000);                                  // drain the bucket at T0+10s
algo().checkAt(l, id, 1, T0);                                  // clock jumps back 10 s → stores ts = T0
// at T0+10s again, the bucket now "refills" 10 tokens it never earned:
assertThat(send(l, id, 10, T0 + 10_000)).isZero();             // FAILS: admits 10
```

**Confirmed** with a throwaway test against Redis 7 (Testcontainers): the token-bucket case admitted
**10 more requests at the same instant** after one backwards jump, with the bucket already empty; the
fixed-window case admitted **15 requests in 700 ms with a limit of 5** (window W+1 → W → W+1).

## Why it matters

The whole point of ThrottleKit is that a limit is never exceeded. Redis failover is a normal production
event, and this turns it into over-admission.

## Suggested fix

Make time monotonic **per key** inside each script: `now = math.max(now, stored_ts)` (or the stored window
index) before doing any maths, and never write a smaller `ts`/`win` than the stored one.
- Fixed / sliding window: if `w < win`, treat it as `w = win`.
- Buckets: `elapsed = max(0, now - ts)` *and* `ts = max(ts, now)` when saving.

## Done when

- A jqwik property feeds timelines with occasional backwards jumps and the bounds in
  `AlgorithmBoundsPropertiesTest` still hold for all four algorithms.
- The reproduction above passes.
