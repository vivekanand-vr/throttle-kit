# ThrottleKit — The rate-limiting algorithms

> How each of the four algorithms works, why it is built the way it is, what it costs, and how it is tested.
> Written for engineers who will operate or extend the limiter, and for technical clients who ask "how does it actually decide?".

**Contents**
1. [The problem the algorithms solve](#1-the-problem-the-algorithms-solve)
2. [What all four have in common](#2-what-all-four-have-in-common)
3. [Choosing an algorithm](#3-choosing-an-algorithm)
4. [Fixed window](#4-fixed-window)
5. [Sliding window counter](#5-sliding-window-counter)
6. [Token bucket](#6-token-bucket)
7. [Leaky bucket](#7-leaky-bucket)
8. [Time: Redis' clock, and what happens when it goes backwards](#8-time-redis-clock-and-what-happens-when-it-goes-backwards)
9. [Overrides, cost and burst](#9-overrides-cost-and-burst)
10. [When Redis is not available: the local fallback](#10-when-redis-is-not-available-the-local-fallback)
11. [The Java side](#11-the-java-side)
12. [Memory](#12-memory)
13. [How the algorithms are tested](#13-how-the-algorithms-are-tested)
14. [Try them yourself: the simulator](#14-try-them-yourself-the-simulator)
15. [Adding a fifth algorithm](#15-adding-a-fifth-algorithm)

---

## 1. The problem the algorithms solve

A rate limiter answers one question, many thousands of times a second: **"has this caller used up its allowance?"**

That sounds like `if (count < limit) count++`. It is not, for two reasons.

**Reason 1: the check and the update must be one step.** With several app servers, a naive limiter reads the counter, compares, then writes. Two servers can read the same value at the same moment and both let the request through. ThrottleKit's own test proves it: 1,000 parallel requests against a limit of 100 were admitted **490, 510, 636 and 549 times** by the naive version (about five to six times the limit), and **exactly 100 times** by every Lua algorithm.

![Naive check-then-act races](diagrams/race-naive.png)

![A Lua script is atomic](diagrams/race-lua.png)

Redis runs a Lua script **without interleaving any other command**, so "read, decide, write" becomes one indivisible step. That is why every algorithm here is a script (§2).

**Reason 2: "per minute" is ambiguous.** Does a limit of 100 per minute mean "at most 100 in each clock minute" or "at most 100 in *any* 60-second stretch"? The four algorithms are four different answers, with different costs and different loopholes. §3 compares them; the figure below shows the same traffic going through all four.

![The same traffic through all four algorithms](diagrams/algo-compare.png)

*That figure is not hand-drawn.* It was produced by `scripts/algo-compare.mjs`, which sends the same synthetic traffic through the simulator endpoint (§14) and plots what the real scripts decided.

---

## 2. What all four have in common

Every algorithm follows the same contract. This is what makes them interchangeable, and what keeps the Java side small.

| Property | What it means |
|---|---|
| **A Lua script, run with `EVALSHA`** | Scripts are loaded once with `SCRIPT LOAD`; every check sends only the 40-character SHA. If Redis answers `NOSCRIPT` (after a restart or `SCRIPT FLUSH`), the service loads the script again and retries once. |
| **One Redis key per (rule, identity)** | A HASH named `rl:{<ruleUuid>:<identity>}:<suffix>`. The braces are a Redis Cluster *hash tag*, so a future multi-key script would still work on a cluster. The suffix (`fw`, `sw`, `tb`, `lb`) stops a rule that changes algorithm from reading old state in the wrong shape. |
| **Time comes from Redis** | Scripts call `TIME`, so every limiter node shares one clock. (Only the simulator and tests pass their own `now`.) |
| **Five return values** | `{ allowed (0\|1), remaining, retry_after_ms, reset_after_ms, now_ms }`. `now_ms` is the time the script used, so Java computes `resetAt` from Redis' clock, not its own. |
| **A TTL on every key** | `PEXPIRE` on each call, so an identity that goes quiet disappears: 2 × window for the window algorithms, 2 × the time to refill or drain for the buckets. Memory is bounded by *active* identities, not all identities ever seen. |
| **`retryAfterMs` is the real wait** | A caller that waits exactly that long is admitted. (The sliding window used to return a lower bound; the property tests now check this for all four.) |
| **Float tolerance** | The bucket and sliding-window scripts compare with a tolerance of 10⁻⁶ units (`EPS`), so `0.1 + 0.2` noise can't reject a request that exactly fits. |
| **Time never goes backwards for a key** | See §8. |
| **`cost`** | A request can cost 1 to 1,000 units (an export might cost 5). It must fit entirely or the request is blocked without spending anything. |

### How a rule's fields become algorithm parameters

A rule always has `limitCount` and `windowSeconds`; `burst` is optional (token and leaky bucket only).

| Algorithm | Parameter 1 | Parameter 2 | Stored in the HASH |
|---|---|---|---|
| Fixed window | `limit = limitCount` | `window_ms = windowSeconds × 1000` | `win`, `count` |
| Sliding window | `limit = limitCount` | `window_ms = windowSeconds × 1000` | `win`, `cur`, `prev` |
| Token bucket | `capacity = burst ?? limitCount` | `refill_per_sec = limitCount / windowSeconds` | `tokens`, `ts` |
| Leaky bucket | `capacity = burst ?? limitCount` | `leak_per_sec = limitCount / windowSeconds` | `level`, `ts` |

---

## 3. Choosing an algorithm

| | Bursts allowed? | Smooth output? | State per key | Accuracy | Best for |
|---|---|---|---|---|---|
| **Fixed window** | Yes, up to **2×** the limit at a window edge | No | 2 fields | Poor at edges | Internal tools; the baseline that shows the flaw |
| **Sliding window counter** | Limited | Mostly | 3 fields | Very good (an estimate) | **Public APIs: the recommended default** |
| **Token bucket** | Yes, up to `capacity`, then steady | No | 2 fields | Exact | User-facing APIs where short bursts are fine (search, uploads) |
| **Leaky bucket** | No, with a small `burst` | Yes | 2 fields | Exact | Protecting a fragile downstream that needs even traffic |

Rules of thumb:

- *"I just want it to work and not be gameable"* → **sliding window**.
- *"Users click in bursts; let them, then slow down"* → **token bucket** with a `burst` larger than the steady rate.
- *"The thing behind us falls over above N requests per second, whatever the average"* → **leaky bucket** with a small `burst`.
- *"It's an internal tool and I'd rather have the cheapest thing"* → **fixed window**, knowing that a caller who times their requests across the edge gets 2×.

The worst-case amount that can be admitted in any period of length `W` (this is what the property tests assert, §13):

| Algorithm | Maximum admitted in any period of length `W` |
|---|---|
| Fixed window | `2 × limit` (across a boundary) |
| Sliding window | `limit` within each fixed window, and at most `2 × limit` in any span of one window length |
| Token bucket | `capacity + rate × W` |
| Leaky bucket | `capacity + rate × W` |

---

## 4. Fixed window

**The idea.** Cut time into fixed blocks (12:00:00–12:00:59, 12:01:00–…). Count requests in the current block. When the block ends, the count starts again from zero.

**State.** `win` (which block we are in: `floor(now / window)`) and `count`.

**On each request.**
1. Work out the current block.
2. If the stored block is older, the count is 0.
3. If `count + cost ≤ limit`: add the cost and allow. Otherwise block, and tell the caller to retry when the block ends.

**The flaw, in one picture.**

![Fixed window boundary burst](diagrams/algo-fixed-window.png)

With a limit of 5 per minute, a caller sends 5 requests at 12:00:59.95 (all allowed) and 5 more at 12:01:00.05 (all allowed, new block): **10 requests in 100 ms against a limit of 5**. The unit test `boundaryBurstAdmitsDoubleTheLimit` documents this on purpose, and the dashboard's simulator shows it live (20 allowed against a limit of 10).

**When it is still the right choice.** It is the cheapest (two fields, no weighting maths), and when the limit is far above anything a client would try to game, the edge effect does not matter. It exists in ThrottleKit mainly as the honest baseline.

**`retryAfterMs`** = time until the current block ends. Always correct: at the next block the count is 0.

**The script** (`apps/limiter-service/src/main/resources/lua/fixed_window.lua`):

```lua
-- Fixed window (baseline, flawed at window edges on purpose). See docs/PRODUCT.md §9.3.
-- KEYS[1] = rl:{<ruleId>:<identity>}:fw
-- ARGV[1] = limit, ARGV[2] = window_ms, ARGV[3] = cost, ARGV[4] = now_ms (0 = use Redis TIME)
-- Returns { allowed (0|1), remaining, retry_after_ms, reset_after_ms, now_ms }
local limit  = tonumber(ARGV[1])
local window = tonumber(ARGV[2])
local cost   = tonumber(ARGV[3])
local now    = tonumber(ARGV[4])
if now == 0 then
  local t = redis.call('TIME')
  now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
end

local win    = math.floor(now / window)
local data   = redis.call('HMGET', KEYS[1], 'win', 'count')
local stored = tonumber(data[1])

-- Time never goes backwards for a key (failover to a replica with a slower clock, an NTP step): a window
-- older than the stored one counts as the stored one. Without this the count reset to 0, and a full
-- limit was admitted again each time the clock stepped back.
if stored ~= nil and stored > win then
  win = stored
  now = math.max(now, win * window)
end

local count = 0
if stored == win then count = tonumber(data[2]) end

local reset_ms = (win + 1) * window - now
local allowed, retry_ms = 0, 0
if count + cost <= limit then
  count = count + cost
  allowed = 1
else
  retry_ms = reset_ms
end

redis.call('HSET', KEYS[1], 'win', win, 'count', count)
redis.call('PEXPIRE', KEYS[1], window * 2)
return { allowed, limit - count, retry_ms, reset_ms, now }
```

---

## 5. Sliding window counter

**The idea.** Keep two counters: the **current** block and the **previous** block. To estimate "how many requests in the last 60 seconds", count the whole current block plus the part of the previous block that still overlaps the last 60 seconds.

![Sliding window counter estimate](diagrams/algo-sliding-window.png)

**State.** `win`, `cur`, `prev`: three numbers.

**The formula.**

```text
into     = how far we are into the current block   (0 … window)
weight   = 1 − into / window                       (1 at the start of a block, 0 at the end)
estimate = cur + prev × weight
allow if estimate + cost ≤ limit
```

**A worked example** (this is the unit test `weightsThePreviousWindowByItsOverlap`). Limit 100 per minute. In the previous minute the caller made 80 requests; in the current minute, 30 so far. We are 15 s (25%) into the current minute:

```text
weight   = 1 − 0.25 = 0.75
estimate = 30 + 80 × 0.75 = 90      → room for 10 more
this request (cost 1) → 91, allowed, remaining = 9
```

**Why it defeats the boundary burst.** The same attack that gives the fixed window 2× (100 requests just before the edge, 100 just after): just after the edge, `prev = 100` with weight ≈ 1, so the estimate is already ≈ 100 and the second burst is blocked (`blocksTheBoundaryBurst`).

**The honest caveat.** The estimate assumes the previous block's requests were spread evenly. If they were all bunched at its very end, a span of one window length can contain up to `2 × limit`. Anything above that would be a bug. Random timelines in the property tests stay close to `limit`.

**`retryAfterMs`** has three cases:
1. *Blocked by the previous block's weight alone* (`cur + cost ≤ limit` but `estimate` is too high): wait until `prev × (1 − t/window) ≤ limit − cur − cost`, solved for `t`.
2. *The current block alone is full*: in the next block it becomes `prev`, so the request still has to wait for it to fade: next block's start, plus `t` from `cur × (1 − t/window) + cost ≤ limit`.
3. *`cost` larger than the limit*: can never fit (the API answers `400 cost_exceeds_limit` before getting here).

Case 2 used to return only "the next block starts", a lower bound that usually produced a second 429. It is now the real wait (`SlidingWindowRetryAfterTest`).

**The script** (`sliding_window.lua`):

```lua
-- Sliding window counter (recommended default). See docs/PRODUCT.md §9.4.
-- KEYS[1] = rl:{<ruleId>:<identity>}:sw
-- ARGV[1] = limit, ARGV[2] = window_ms, ARGV[3] = cost, ARGV[4] = now_ms (0 = use Redis TIME)
-- Returns { allowed (0|1), remaining, retry_after_ms, reset_after_ms, now_ms }
local limit  = tonumber(ARGV[1])
local window = tonumber(ARGV[2])
local cost   = tonumber(ARGV[3])
local now    = tonumber(ARGV[4])
if now == 0 then
  local t = redis.call('TIME')
  now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
end

-- Float tolerance: sums like 0.1 + 0.2 must not reject a request that exactly fits.
local EPS = 0.000001

local w    = math.floor(now / window)
local data = redis.call('HMGET', KEYS[1], 'win', 'cur', 'prev')
local win  = tonumber(data[1])
local cur  = tonumber(data[2]) or 0
local prev = tonumber(data[3]) or 0

-- Time never goes backwards for a key (failover to a replica with a slower clock, an NTP step): a window
-- older than the stored one counts as the stored one. Without this the counts of a later window were
-- used with an older window's weight, and the stored window index went backwards.
if win ~= nil and win > w then
  w = win
  now = math.max(now, w * window)
end

if win == nil then            -- first request ever
  cur, prev = 0, 0
elseif w == win + 1 then      -- rolled into the next window
  prev, cur = cur, 0
elseif w > win + 1 then       -- idle for 2+ windows
  prev, cur = 0, 0
end

local into     = now - w * window
local weight   = 1 - (into / window)
local estimate = cur + prev * weight
local reset_ms = window - into

local allowed, retry_ms = 0, 0
if estimate + cost <= limit + EPS then
  cur = cur + cost
  estimate = estimate + cost
  allowed = 1
else
  local room = limit - cur - cost
  if room >= 0 and prev > 0 then
    -- Blocked by the previous window's weight alone: wait until prev * (1 - t/window) <= room.
    local t_needed = (1 - room / prev) * window
    retry_ms = math.max(1, math.ceil(t_needed - into))
  elseif cost <= limit and cur > 0 then
    -- The current window alone is full. In the next window it becomes prev, so the request still has
    -- to wait for it to fade: cur * (1 - t/window) + cost <= limit, with t counted from that window's
    -- start. (Waiting only until the next window starts was a lower bound: a second 429.)
    local t_next = (1 - (limit - cost) / cur) * window
    retry_ms = reset_ms + math.max(0, math.ceil(t_next))
  else
    retry_ms = reset_ms                            -- cost > limit: it can never fit
  end
end

redis.call('HSET', KEYS[1], 'win', w, 'cur', cur, 'prev', prev)
redis.call('PEXPIRE', KEYS[1], window * 2)
return { allowed, math.max(0, math.floor(limit - estimate)), retry_ms, reset_ms, now }
```

---

## 6. Token bucket

**The idea.** A bucket holds up to `capacity` tokens and refills at a steady rate. Each request takes `cost` tokens. If there are not enough, the request is blocked. A caller that has been quiet has a full bucket, so it can burst up to `capacity`, then is held to the refill rate.

![Token bucket level over time](diagrams/algo-token-bucket.png)

**State.** `tokens` and `ts` (when `tokens` was last updated).

**Lazy refill.** There is no timer. On each request the script works out how much has accrued since the last one:

```text
tokens = min(capacity, tokens + (now − ts) / 1000 × refill_per_sec)
allow if tokens ≥ cost   (then tokens −= cost)
```

**A worked example** (`TokenBucketAlgorithmTest`). Limit 10 per 10 s: capacity 10, refill 1 token/s. A fresh caller sends 10 at once: all allowed, `remaining = 0`. The 11th is blocked with `retryAfterMs = 1000` (one token needs one second) and `resetAt` 10 s ahead (the bucket is full again). Three seconds later, 3 more requests fit.

**`burst`** sets the capacity independently of the rate. `limit 100 per 60 s, burst 3` means "steady 100 a minute, but never more than 3 at once".

**`retryAfterMs`** = `ceil((cost − tokens) / refill_per_sec × 1000)`. Exact.

**The script** (`token_bucket.lua`):

```lua
-- Token bucket with lazy refill. See docs/PRODUCT.md §9.5.
-- KEYS[1] = rl:{<ruleId>:<identity>}:tb
-- ARGV[1] = capacity, ARGV[2] = refill_per_sec, ARGV[3] = cost, ARGV[4] = now_ms (0 = use Redis TIME)
-- Returns { allowed (0|1), remaining, retry_after_ms, reset_after_ms, now_ms }
local capacity = tonumber(ARGV[1])
local rate     = tonumber(ARGV[2])
local cost     = tonumber(ARGV[3])
local now      = tonumber(ARGV[4])
if now == 0 then
  local t = redis.call('TIME')
  now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
end

-- Float tolerance: sums like 0.1 + 0.2 must not reject a request that exactly fits.
local EPS = 0.000001

local data   = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(data[1])
local ts     = tonumber(data[2])
if tokens == nil then
  tokens, ts = capacity, now
end

-- Time never goes backwards for a key (failover to a replica with a slower clock, an NTP step). Without
-- this, the older time was stored as ts and the same interval was refilled twice.
if now < ts then now = ts end

local elapsed = now - ts
tokens = math.min(capacity, tokens + (elapsed / 1000.0) * rate)

local allowed, retry_ms = 0, 0
if tokens + EPS >= cost then
  tokens = math.max(0, tokens - cost)
  allowed = 1
else
  retry_ms = math.ceil(((cost - tokens) / rate) * 1000)
end

local reset_ms = math.ceil(((capacity - tokens) / rate) * 1000)
redis.call('HSET', KEYS[1], 'tokens', tokens, 'ts', now)
redis.call('PEXPIRE', KEYS[1], math.ceil((capacity / rate) * 1000) * 2)
return { allowed, math.floor(tokens), retry_ms, reset_ms, now }
```

---

## 7. Leaky bucket

**The idea.** A bucket with a hole in the bottom. Each request pours `cost` units of water in; water drains at a constant rate. If a request would overflow the bucket, it is rejected.

![Leaky bucket meter](diagrams/algo-leaky-bucket.png)

**State.** `level` and `ts`.

```text
level = max(0, level − (now − ts) / 1000 × leak_per_sec)
allow if level + cost ≤ capacity   (then level += cost)
```

**A worked example** (`LeakyBucketAlgorithmTest`). Capacity 5, drains 1 unit/s. Five requests fill it. Two seconds later, 2 more fit.

> **An honest note.** In this "meter" form the leaky bucket admits exactly the same requests as a token bucket of the same size; the two are mirror images (water level up where token level is down). Its *smoothing* comes from configuration: set a **small `burst`** (1–5) and requests can only get through at about the leak rate, which is what protects a fragile downstream. A real *queueing* leaky bucket (requests wait instead of being rejected) belongs in the SDK and is listed under future work in [PRODUCT.md §23](PRODUCT.md#23-future-work).

**`retryAfterMs`** = `ceil((level + cost − capacity) / leak_per_sec × 1000)`. Exact.

**The script** (`leaky_bucket.lua`):

```lua
-- Leaky bucket, meter variant. See docs/PRODUCT.md §9.6.
-- KEYS[1] = rl:{<ruleId>:<identity>}:lb
-- ARGV[1] = capacity, ARGV[2] = leak_per_sec, ARGV[3] = cost, ARGV[4] = now_ms (0 = use Redis TIME)
-- Returns { allowed (0|1), remaining, retry_after_ms, reset_after_ms, now_ms }
local capacity = tonumber(ARGV[1])
local rate     = tonumber(ARGV[2])
local cost     = tonumber(ARGV[3])
local now      = tonumber(ARGV[4])
if now == 0 then
  local t = redis.call('TIME')
  now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
end

-- Float tolerance: sums like 0.1 + 0.2 must not reject a request that exactly fits.
local EPS = 0.000001

local data  = redis.call('HMGET', KEYS[1], 'level', 'ts')
local level = tonumber(data[1]) or 0
local ts    = tonumber(data[2]) or now

-- Time never goes backwards for a key (failover to a replica with a slower clock, an NTP step). Without
-- this, the level rose and the same interval later drained twice.
if now < ts then now = ts end

level = math.max(0, level - ((now - ts) / 1000.0) * rate)

local allowed, retry_ms = 0, 0
if level + cost <= capacity + EPS then
  level = math.min(capacity, level + cost)
  allowed = 1
else
  retry_ms = math.ceil(((level + cost - capacity) / rate) * 1000)
end

local reset_ms = math.ceil((level / rate) * 1000)
redis.call('HSET', KEYS[1], 'level', level, 'ts', now)
redis.call('PEXPIRE', KEYS[1], math.ceil((capacity / rate) * 1000) * 2)
return { allowed, math.floor(capacity - level), retry_ms, reset_ms, now }
```

---

## 8. Time: Redis' clock, and what happens when it goes backwards

**One clock for everyone.** App servers' clocks drift. If each node used its own, a limit would depend on which node answered. Every script reads `TIME` from Redis, so all nodes agree.

**The clock can still step back.** After a failover to a replica whose clock is a little behind, or an NTP correction, `TIME` can return a value *smaller* than one the key has already seen. A naive script then miscounts. This was measured on the first version:

| Algorithm | What a backwards step did |
|---|---|
| Fixed window | The stored block no longer matched, so the count reset to 0: **15 requests were admitted in 700 ms at a limit of 5** (window W+1 → W → W+1). |
| Token bucket | The older time was stored as `ts`, so the same interval was refilled twice: **10 more requests at the same instant**, with the bucket already empty. |
| Sliding window | The stored block index went backwards, so the next step forward "rolled over" the count into `prev` and admitted extra requests. |
| Leaky bucket | Already consistent (the level is a straight-line function of time, so a step back and forward cancel out). It gets the same clamp so all four behave alike. |

**The fix: time is monotonic per key.** Each script uses the latest time that key has seen: a bucket uses `max(now, ts)`; a window older than the stored one counts as the stored one. A key's counters simply *pause* until the clock catches up. The cost is that such a key under-admits for the length of the step; the benefit is that a limit is never exceeded because of a clock fault.

**How it is tested.** `ClockGoingBackwardsTest` reproduces each case above. The property tests generate timelines in which about 1 step in 15 moves the clock back by up to 5 s, and check every bound against the *latest time seen*.

**Simulator and tests** pass an explicit `now` (milliseconds) as the fourth argument; `0` means "use Redis `TIME`". Production always sends 0.

---

## 9. Overrides, cost and burst

**Overrides** change the *numbers* for particular callers; the algorithm and the failure mode always come from the rule. The most specific match wins:

![Override resolution order](diagrams/override-resolution.png)

- `key:partner_acme` → this exact identity.
- `tier:enterprise` → every request whose `attributes.tier` is `enterprise`.
- otherwise the rule's own numbers.

The effective numbers become an `EffectiveLimit` (§11) and are used for the Redis parameters, for `limit` in the response, and for the check below.

**Cost.** `cost` is 1 by default, at most 1,000. If it is larger than the most the rule can ever admit for this caller (`limit` for the window algorithms, `capacity` for the buckets), the request could never succeed, and a finite `retryAfterMs` would send a well-behaved client into an endless retry loop. So the API answers **`400 cost_exceeds_limit`** (naming the maximum) before calling Redis, and nothing is spent.

**Burst.** Only the buckets accept `burst` (the API rejects it for window algorithms). `burst` empty means `capacity = limit`.

---

## 10. When Redis is not available: the local fallback

If a Redis call times out (50 ms), errors, or the circuit is open, the rule's **failure mode** decides ([PRODUCT.md §14](PRODUCT.md#14-failure-handling)):

- **`FAIL_CLOSED`**: block, `retryAfterMs = 1000`, `degraded = true`. For things that must not be abused when unprotected (logins, payments).
- **`FAIL_OPEN`**: a **local fallback limiter** decides, and the decision is marked `degraded = true`.

The fallback is an in-memory **token bucket per identity per node**, whatever the rule's algorithm, because it is the simplest algorithm that bounds both burst and rate. Its capacity and refill rate are the rule's numbers divided by the configured node count (`throttlekit.fallback.node-count`, at least 1), so a fleet of 3 nodes still roughly respects the limit while Redis is away. *Fail-open therefore means "limited less precisely", not "not limited at all".* It measures time with a monotonic clock, and its buckets are dropped when the circuit closes again.

Limitation: with unevenly balanced traffic, some identities get a little more than their share during an outage.

---

## 11. The Java side

```text
apps/limiter-service/src/main/java/dev/throttlekit/limiter/algorithm/
├── Algorithm.java               enum: FIXED_WINDOW, SLIDING_WINDOW, TOKEN_BUCKET, LEAKY_BUCKET (key suffix, script path)
├── RateLimitAlgorithm.java      interface: check(limit, identity, cost), checkAt(…, nowMillis)
├── LuaRateLimitAlgorithm.java   shared plumbing: build the key, call the script, map the 5 values
├── FixedWindowAlgorithm.java    ┐
├── SlidingWindowAlgorithm.java  │ each supplies only its two parameters
├── TokenBucketAlgorithm.java    │
├── LeakyBucketAlgorithm.java    ┘
├── RateLimitAlgorithms.java     look up by type; preload all scripts at start-up
├── EffectiveLimit.java          the numbers after override resolution; keyScope; maxCost()
├── Decision.java                allowed, limit, remaining, resetAt, retryAfterMs, ruleVersion, degraded
├── RedisKeys.java               builds and validates rl:{<uuid>:<identity>}:<suffix>
├── RedisWarmUp.java             2,000 real script calls before the web server starts
└── lua/
    ├── LuaScript.java           a script's source and SHA-1
    └── LuaScriptExecutor.java   EVALSHA, SCRIPT LOAD, retry once on NOSCRIPT, timing metric
```

- **`RedisKeys`** validates input so a crafted identity can't inject `{` or `}` into the hash tag or blow up key sizes: identities are 1–128 characters from `A–Z a–z 0–9 . _ : @ / -`. The first part of the key is the rule's **UUID** (`EffectiveLimit.keyScope`), not its name: a rule that is deleted and created again under the same name gets a new UUID and starts with fresh counters instead of inheriting throttled identities.
- **`LuaScriptExecutor`** records `throttlekit_redis_seconds{script}` for every call, and counts `NOSCRIPT` reloads.
- **`DecisionService`** is the hot path around all of this: cached rule → override → one guarded call → failure policy → metrics → event. See [PRODUCT.md §6.4](PRODUCT.md#64-request-lifecycle-detailed).

---

## 12. Memory

Measured with `deploy/bench/memory-per-key.sh` (Redis 7.4.7, 200,000 keys per algorithm created by the real scripts through `redis-cli --pipe`, keys in the real format `rl:{<uuid>:<identity>}:<suffix>`):

| Algorithm | Short identity (`user_123456`) | Hashed identity (`h:` + 64 hex, what the SDKs send for odd identities) |
|---|---|---|
| Fixed window | 180 bytes/key → **171 MB per million keys** | 244 bytes/key → 232 MB |
| Sliding window | 188 bytes/key → **179 MB per million keys** | 252 bytes/key → 240 MB |
| Token bucket | 181 bytes/key → **172 MB per million keys** | 244 bytes/key → 232 MB |
| Leaky bucket | 180 bytes/key → **171 MB per million keys** | 244 bytes/key → 232 MB |

The sliding window's third field costs 8 bytes. Because every key has a TTL (2 × window), memory follows the number of identities *active in the last two windows*, not all identities ever seen. Redis runs with `maxmemory-policy volatile-ttl`, so if memory does fill up it evicts the keys closest to expiry first.

---

## 13. How the algorithms are tested

| Test (in `apps/limiter-service/src/test/…/algorithm/`) | What it proves |
|---|---|
| `NaiveLimiterRaceTest` (`naive/`) | The check-then-act version admits far more than the limit (490–1,000 of 1,000 at limit 100), kept in the repo because it justifies everything else |
| `AtomicAlgorithmsRaceTest` | The same 1,000-request burst admits **exactly 100** for every Lua algorithm |
| `FixedWindow…`, `SlidingWindow…`, `TokenBucket…`, `LeakyBucket…Test` | Worked examples from this document, edge cases, cost handling |
| `AlgorithmBoundsPropertiesTest` (jqwik, 250 random timelines × 4 algorithms) | For *any* generated timeline: every window admits at most its bound (§3); blocked ⇒ `retryAfterMs > 0`; allowed ⇒ `retryAfterMs = 0`; a caller who waits exactly `retryAfterMs` is admitted; all of that with occasional backwards clock steps |
| `ClockGoingBackwardsTest` | The exact reproductions of §8 |
| `SlidingWindowRetryAfterTest` | `retryAfterMs` when the current window alone is full |
| `LuaScriptExecutorTest` | `EVALSHA`, `NOSCRIPT` recovery after `SCRIPT FLUSH` |
| `RedisKeysTest` | Key format; unsafe identities rejected; UUIDs accepted |
| `CostExceedsLimitTest` (`api/`) | `400 cost_exceeds_limit` for all four algorithms, with burst and with overrides |

Every test uses a real Redis in a container (Testcontainers), never a mock, because the point is to test the scripts.

---

## 14. Try them yourself: the simulator

`POST /v1/rules/{name}/simulate` runs a synthetic traffic pattern through the **real scripts** with a **synthetic clock**, against throwaway `sim:` keys that are deleted afterwards, so nothing real is touched.

```bash
curl -X POST http://localhost:8080/v1/rules/public-api/simulate \
  -H "Authorization: Bearer $ADMIN_KEY" -H "Content-Type: application/json" \
  -d '{
        "draft":   { "algorithm": "FIXED_WINDOW", "limitCount": 10, "windowSeconds": 10 },
        "pattern": { "shape": "BOUNDARY_ATTACK", "requests": 30, "overSeconds": 10 }
      }'
# → { "allowed": 20, "blocked": 10, "firstBlockAt": 11, "timeline": [ { "tMs": 4500, "allowed": true, "remaining": 9 }, … ] }
```

- `draft` is optional: leave it out to simulate the saved rule. With it, you preview **unsaved** numbers.
- `shape`: `UNIFORM`, `BURST_START`, `BOUNDARY_ATTACK`, or `RANDOM` (a fixed seed, so runs repeat).
- Up to 10,000 requests; every request costs 1.

In the dashboard it is on every rule's page: change the algorithm or the numbers in the form, press **Run**, and see the bars before you save.

![The simulator in the dashboard: a fixed window lets 20 through a boundary attack](screenshots/dashboard-rule-editor.png)

The same draft as a **sliding window** lets exactly 10 through:

![The same attack against a sliding window](screenshots/dashboard-simulator-sliding.png)

---

## 15. Adding a fifth algorithm

1. **Write the script** `apps/limiter-service/src/main/resources/lua/<name>.lua`. Keep the contract of §2: `KEYS[1]` = the key, `ARGV = [p1, p2, cost, now_ms]`, return the five values, use `TIME` when `now_ms = 0`, clamp time to the stored time, set a `PEXPIRE`.
2. **Add the enum value** in `Algorithm` (key suffix and script path) and to the CHECK constraint in a new Flyway migration (`rate_rule.algorithm`).
3. **Add a subclass** of `LuaRateLimitAlgorithm` that supplies the two parameters and the reported limit, and make it a Spring bean. `RateLimitAlgorithms` refuses to start if any enum value has no implementation.
4. **Teach `EffectiveLimit.maxCost()`** what the largest admissible cost is.
5. **Add the algorithm to the OpenAPI spec** (`packages/contracts/openapi.yaml`), regenerate types (`pnpm contracts:gen`), and add it to the dashboard's algorithm select.
6. **Tests:** a worked-example test class, a case in `AlgorithmBoundsPropertiesTest` with the algorithm's theoretical bound, and a row in `ClockGoingBackwardsTest`.
7. **Document it here**, with a figure from `scripts/algo-compare.mjs` (add it to the `ALGORITHMS` list).
