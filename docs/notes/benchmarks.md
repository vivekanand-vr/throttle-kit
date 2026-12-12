# ThrottleKit — Benchmarks

> Measured numbers, how they were measured, what limited them, and what has **not** been measured yet.
> Every figure here comes from a run on the machine described below; nothing is extrapolated or estimated.

**Contents**
1. [Headline numbers](#1-headline-numbers)
2. [The machine and the setup](#2-the-machine-and-the-setup)
3. [Method](#3-method)
4. [Steady load: how much one node can do](#4-steady-load-how-much-one-node-can-do)
5. [Overload: the spike](#5-overload-the-spike)
6. [When Redis stalls or dies](#6-when-redis-stalls-or-dies)
7. [The first request after a start-up](#7-the-first-request-after-a-start-up)
8. [Redis connections: shared or pooled](#8-redis-connections-shared-or-pooled)
9. [Memory per million keys](#9-memory-per-million-keys)
10. [Where the time goes](#10-where-the-time-goes)
11. [What limits the numbers, and caveats](#11-what-limits-the-numbers-and-caveats)
12. [Not measured yet](#12-not-measured-yet)
13. [How to reproduce](#13-how-to-reproduce)

---

## 1. Headline numbers

| Question | Answer (single limiter node, this machine) |
|---|---|
| How fast is one decision? | **p50 1.6 ms, p99 9 ms** at 5,000 checks/s, measured by the caller (k6), including HTTP. Inside the service: about **0.5 ms median / 2 ms p99** under mixed 1,000/s load. |
| Sustained throughput with no degradation | **~10,000 checks/s**, 0 failed requests, p99 **22–39 ms** |
| Throughput before the node starts shedding | **~12,500 checks/s** with 99.8% answered by Redis; **~14,200/s** with 95% |
| What happens above that? | The node **sheds the excess to the rule's failure policy** instead of queueing: no errors, no circuit-breaker flapping (§5) |
| Redis memory per million keys | **171–179 MB** (short identities), **232–240 MB** (hashed identities), per algorithm (§9) |
| Redis down for 10 s | Every check still answered; the circuit opened 3.6 s in and closed ~4 s after Redis returned (§6) |
| First check after a restart | **median 20 ms, max 26 ms** (was 190–240 ms) (§7) |
| Shared Redis connection vs a pool of 32 | The pool was clearly worse: 46–73% of checks degraded vs 0–11% (§8) |

These are numbers for **one laptop running everything**, including the load generator and Redis inside Docker Desktop's VM. Read §11 before quoting them to anyone.

---

## 2. The machine and the setup

| | |
|---|---|
| CPU | Intel Core Ultra 9 185H (16 cores, 22 threads) |
| RAM | 31.4 GB |
| OS | Windows 11 Pro 10.0.26300 |
| Docker | Docker Desktop 29.7.2 (WSL2 VM with 22 CPUs and 16 GB) |
| Limiter | Spring Boot (3.5 for most runs; 4.2.0 for the start-up measurement), Java 21.0.13, `-XX:+UseZGC -Xms1g -Xmx1g`, virtual threads |
| Redis | 7.4.7 in Docker (port-forwarded to the host) |
| PostgreSQL | 16 (alpine) in Docker |
| Load generator | k6 v2.4.0 (native Windows binary), **on the same machine** |
| Rule | `TOKEN_BUCKET`, 100 per 60 s, 50,000 distinct identities (so most checks create a fresh key) |

Everything shares one CPU and one network stack. Load generator, limiter and Redis compete for the same cores, and every Redis round trip goes through Docker Desktop's port forwarding. That makes these numbers **pessimistic** for production hardware, and also *noisy*: see §11.

---

## 3. Method

- **Open-loop load.** k6 `constant-arrival-rate`: it sends requests at a fixed rate whether or not the server keeps up, which is how real traffic behaves. (A closed loop that waits for each answer hides overload.) Scripts are in `deploy/k6/`.
- **Duration:** 60 s per step (30–40 s for the connection and stall runs).
- **Every result is checked for degradation.** A fast answer from the *failure policy* looks identical to a fast answer from Redis, so the scripts read the `degraded` field of every decision, and the runner compares the limiter's own counters before and after (`decisions`, `degraded`, circuit-open, timeouts, bulkhead-full). An early version of these benchmarks without that check reported healthy latencies while most requests had silently bypassed Redis.
- **Failures** are k6's own failed requests (connection refused, timeouts, non-200).

---

## 4. Steady load: how much one node can do

Token bucket, 50,000 identities, 60 s each. Latency is what the *caller* measures (HTTP, JSON and the decision), in ms.

| Target rate | Achieved | p50 | p95 | p99 | max | Failed | Degraded (answered by the failure policy) |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 5,000/s | 4,998/s | **1.63** | 3.96 | **9.1** | 57 | 0 | 0% |
| 10,000/s | 9,854/s | 4.85 | 21.0 | **39.1** | 202 | 0 | 0% |
| 12,500/s | 12,252/s | 7.2 | 27.7 | 51.7 | 208 | 0 | 0.21% (1,598 of 735,180) |
| 15,000/s | 14,243/s | 16.6 | 53.6 | 95.2 | 285 | 0 | 5.0% (43,107 of 854,888) |

Reading it:
- Up to ~10,000/s the node answers everything from Redis, with a p99 in the tens of milliseconds.
- Beyond that the **bulkhead** (500 concurrent Redis calls per node) starts to refuse the excess. Those checks are answered immediately by the failure policy and counted as `degraded`, and the circuit breaker is **not** involved (see the circuit breaker entry in [design.md](design.md#the-circuit-breaker-judges-redis-not-the-node)): at 15,000/s the breaker stayed closed.
- "Dropped iterations" in k6 (not shown) is the generator failing to keep up, not the limiter.

---

## 5. Overload: the spike

`deploy/k6/spike.js`: 1,000/s for 30 s, ramp to 30,000/s in 10 s, hold 30 s, back to 1,000/s. The machine could not generate or serve 30,000/s, so this is an *overload* test: what does the node do when it cannot keep up?

| Result | |
|---|---|
| Served | 706,385 requests (8,817/s on average over the run) |
| Failed requests | 177 (0.02%) |
| Degraded | 59% (the excess was shed to the failure policy by the bulkhead) |
| p50 / p99 / max | 29 ms / 218 ms / 1.36 s |
| Circuit breaker | **never opened** |

The point: under 2–3× overload the node **stays up, keeps answering, and degrades gracefully**, instead of queueing until everything times out. Before the circuit breaker fix, the same test made the circuit open and degraded about 100% of checks for the whole spike; now only the excess is shed.

---

## 6. When Redis stalls or dies

Method: 5,000 checks/s for 40 s; at t = 20 s `docker pause` the Redis container for N seconds, then `docker unpause`.

| Event | Degraded decisions | p99 | Circuit |
|---|---:|---:|---|
| **1-second stall** | 6,582 of 198,693 (3.3%) | 121 ms | **stayed closed** (the stall is shorter than the 5 s window needs to fail 50%) |
| **10-second outage** | 85,810 of 160,773 | 411 ms | opened 3.6 s in; closed again ~4 s after Redis returned |
| Right after the outage | 247 of 93,023 | 138 ms | closed |

Every check was **answered** throughout (0 failed HTTP requests): fail-open rules were limited locally, fail-closed rules blocked. See [PRODUCT.md §14](../PRODUCT.md#14-failure-handling) and [design.md](design.md#the-circuit-breaker-judges-redis-not-the-node) for why the breaker is built this way (a 1-second stall used to degrade 25,000 checks).

*Caveat:* `docker pause` freezes Redis with the commands sent during the pause waiting on its connection. When it resumes it answers that backlog, which made the breaker open once more for ~5 s a second after recovery. A crashed Redis drops its connections, so it has no such backlog.

---

## 7. The first request after a start-up

A cold JVM is slow for its first requests (class loading, JIT, a new connection, a first database lookup for the key). With the SDK's 50 ms timeout, that used to mean the first checks of every deploy **failed open**.

| | First authenticated check after the node reports ready |
|---|---|
| Before (Redis warm-up only) | 190–240 ms, every start |
| After (`StartupWarmUp` before readiness) | **median 20 ms, min 16, max 26 ms; 0 of 10 starts over 50 ms** (jar on the host, Node client, new connection) |

The same measurement behind Docker's port forwarding reads ~28 ms higher. How the warm-up works: [PRODUCT.md §14.2](../PRODUCT.md#142-resilience4j-settings) and the diagram there.

---

## 8. Redis connections: shared or pooled

Open question from Phase 2: is one multiplexed Lettuce connection for the hot path enough, or does a pool of connections lower p99?

10,000 checks/s for 30 s per run, three alternating runs per setup, after a quiet-machine check (48,531 serial Redis pings, 1 over 10 ms, none over 50 ms):

| | Run 1 | Run 2 | Run 3 | Redis connections |
|---|---|---|---|---:|
| **Shared** (default) | p99 27 ms, 0% degraded | p99 359 ms, 11% degraded | p99 25 ms, 0% degraded | 4 |
| **Pool of 32** | p99 1.21 s, 73% degraded | p99 297 ms, 48% degraded | p99 273 ms, 46% degraded | 41 |

The shared connection wins: two clean runs and one noisy one, against a pool that was degraded in all three. Borrowing and returning a connection per command, and ten times the connections, cost more than the head-of-line waiting the pool was meant to avoid. `throttlekit.redis.share-connection=false` switches to the pool for anyone who wants to measure on their own hardware. (Two earlier attempts at this comparison were unusable because the host was stalling, and one because Redis was shut down underneath it; those are not reported.)

A related finding from the same work: the *decision-event pipeline* opened a new Redis connection for every batch (25,477 connections in four minutes); it now borrows from a small pool (5 connections, same load).

---

## 9. Memory per million keys

`deploy/bench/memory-per-key.sh`: 200,000 keys per algorithm created by the real scripts, in the real key format (`rl:{<ruleUuid>:<identity>}:<suffix>`), Redis 7.4.7; bytes per key is the growth of `used_memory` divided by the key count.

| Algorithm | Short identity (`user_123456`) | Hashed identity (`h:` + 64 hex) | `MEMORY USAGE` of one key (short / hashed) |
|---|---:|---:|---:|
| Fixed window | 180 B → **171 MB / 1M keys** | 244 B → 232 MB | 136 / 200 B |
| Sliding window | 188 B → **179 MB / 1M keys** | 252 B → 240 MB | 144 / 208 B |
| Token bucket | 181 B → **172 MB / 1M keys** | 244 B → 232 MB | 136 / 200 B |
| Leaky bucket | 180 B → **171 MB / 1M keys** | 244 B → 232 MB | 136 / 200 B |

Every key has a TTL (2 × window, or 2 × the time to refill or drain), so memory follows the identities **active in the last two windows**. Planning rule: about **200 bytes per active identity**, plus whatever your identity strings add. Redis is configured with `maxmemory-policy volatile-ttl`.

---

## 10. Where the time goes

Measured while the node was running 10,000 checks/s (JFR profile, Redis `INFO commandstats`, the limiter's own timers):

- **The JVM is not the bottleneck.** Average CPU was about 14% for the limiter process; ZGC paused 5.5 ms in total. Hot methods are flat framework overhead (Tomcat, Micrometer); the largest allocator is Tomcat's request bookkeeping, not ThrottleKit code.
- **Redis does its work in microseconds.** `EVALSHA` averaged **35 µs per call** inside Redis, `XADD` (the decision stream) 6 µs. The script is not the cost.
- **The rest is the round trip.** The limiter measured ~5 ms per Redis call on average at 10,000/s, against ~35 µs of Redis execution: the difference is the network path (here: Windows → Docker Desktop's VM) and queueing behind other requests on the connection.

**Conclusion:** the ceiling on this machine comes from the environment (a shared CPU and Docker Desktop's network path), not from the algorithms or the JVM. Redis on a real network, with the load generator elsewhere, should do better; that is untested.

---

## 11. What limits the numbers, and caveats

- **One machine for everything.** Load generator, limiter and Redis share CPU. Docker Desktop adds a virtual network hop for every Redis call.
- **This host is noisy.** On several occasions during these benchmarks the machine stalled on its own (the same unchanged build went from 0% to 80% degraded between runs, and recovered by itself). Results above come from runs with no such stall, checked with a Redis ping test, but they are single runs and **should be treated as ±30% on latency**. The connection comparison (§8) repeated each setup three times for this reason.
- **Token bucket only for throughput.** The steady-load ladder used a token bucket; the other algorithms differ by a few CPU instructions in Lua, but were not each run at 10,000/s.
- **Windows and Docker Desktop.** A Linux host with Docker on the same kernel would remove a layer.
- **Not a capacity guarantee.** For sizing, repeat §13 on the target hardware.

---

## 12. Not measured yet

The scripts exist; the numbers have not been collected:

| Scenario | Script | Status |
|---|---|---|
| Single node, **sliding window**, 50k identities | `deploy/k6/steady.js` (point `RULE_ID` at a sliding-window rule) | Not run |
| Single node, **one hot identity** | `deploy/k6/hot-key.js` | Not run |
| **3 limiter nodes**, one Redis | `deploy/k6/steady.js` against a load balancer | Not run |
| **Through the Express SDK**, end to end | `deploy/k6/sdk-express.js` | Not run |
| **SDK local token reservation** (take 10 tokens at once, spend them locally; latency vs accuracy) | `deploy/bench/reservation.mjs` | Script written, not run |
| **Soak** (hours at moderate load, looking for leaks) | `deploy/k6/soak.js` | Not run |

---

## 13. How to reproduce

```bash
# Infra and the limiter (any way you like; the numbers above used the jar on the host)
pnpm infra:up
./mvnw -pl apps/limiter-service spring-boot:run

# One rule and one CHECK key (see deploy/demo/seed.sh), then:
k6 run -e BASE_URL=http://localhost:8080 -e API_KEY=<CHECK key> -e RULE_ID=<rule> -e RATE=10000 -e DURATION=60s deploy/k6/steady.js
k6 run -e BASE_URL=... -e API_KEY=... deploy/k6/spike.js
k6 run -e RATE=3000 -e DURATION=1h deploy/k6/soak.js           # soak
N=1000000 deploy/bench/memory-per-key.sh                        # memory per million keys
```

`steady.js` fails its own thresholds when p99 ≥ 10 ms, more than 0.1% of requests fail, or more than 0.1% of decisions are `degraded`, so a run that "passes" really was served by Redis. Always compare the limiter's `throttlekit_decisions_total{degraded=...}` before and after a run.
