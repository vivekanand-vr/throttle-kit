# ThrottleKit — Demo guide

> A complete explanation of the application for a client, plus a 20-minute demo script you can run from this repository.
> Written for the person **giving the demo**. Everything the client will see has a screenshot here, so you can rehearse without the stack.

**Contents**
1. [The 60-second version](#1-the-60-second-version)
2. [The idea in plain language](#2-the-idea-in-plain-language)
3. [What the client gets](#3-what-the-client-gets)
4. [Before the demo: set-up and pre-flight](#4-before-the-demo-set-up-and-pre-flight)
5. [The 20-minute demo script](#5-the-20-minute-demo-script)
6. [Questions clients ask, with answers](#6-questions-clients-ask-with-answers)
7. [If something goes wrong during the demo](#7-if-something-goes-wrong-during-the-demo)
8. [Cheat sheet](#8-cheat-sheet)

![The 20-minute demo](diagrams/demo-flow.png)

---

## 1. The 60-second version

**ThrottleKit decides, in about a millisecond, whether a caller has used up its allowance, and it stays correct when you run many servers.**

- Your apps call it (or use a one-line plug-in) before doing work. The answer is *allowed* or *not allowed, retry in N seconds*.
- Limits are **rules you edit in a web dashboard**, live, with no restart and no deploy. A change reaches every server in under a second.
- If the limiter's own storage fails, **each rule says what to do**: keep serving with a local, slightly looser limit (fail open), or block (fail closed). Your app never goes down because rate limiting did.
- You see **live traffic**: how much is allowed, how much is throttled, and *who* is being throttled the most.

> **One-sentence pitch:** "It's a rate limiter you can run yourself, change from a dashboard, and trust when things break."

---

## 2. The idea in plain language

**Why rate limiting at all?** An API with no limit can be taken down by one buggy script, one scraper or one attacker. A limit says "100 requests a minute per customer", so one customer's mistake does not become everyone's outage. It also protects *you*: a login form without a limit is a free password-guessing tool.

**Why is it hard?** Two reasons, and the demo shows both:

1. **Many servers share one allowance.** If each server counts on its own, a customer talking to 5 servers gets 5× the limit. And if servers read the count, then write it, two of them can read the same number at the same instant and both say yes. In ThrottleKit's own test, a naive limiter let through **490 to 636** of 1,000 simultaneous requests against a limit of **100**. ThrottleKit lets through **exactly 100**, because the check-and-count is one indivisible step inside Redis.
2. **"100 per minute" is ambiguous.** Does the minute restart at 12:01:00, or slide with every request? A limiter that restarts on the clock can be fooled: 100 requests at 12:00:59, 100 more at 12:01:00 — **200 in a second**. ThrottleKit offers four algorithms; the recommended default (sliding window) blocks that trick. (Full detail: [ALGORITHMS.md](ALGORITHMS.md).)

![Architecture](diagrams/architecture.png)

**The pieces, in one paragraph each**

- **Limiter service** (Java, Spring Boot): the part that answers "may this request pass?". It keeps counters in **Redis** and rules in **PostgreSQL**, and it is the only part your apps talk to on the hot path.
- **Dashboard** (Next.js): where operators manage rules and keys, watch live traffic, and test a rule before saving it.
- **Aggregator** (Node.js): reads a stream of every decision and turns it into the live numbers on the dashboard. If it is down, decisions are unaffected.
- **SDKs**: a Node (Express) middleware and a Spring Boot annotation, so adding rate limiting to an app is one line.
- **Prometheus + Grafana**: metrics and ready-made dashboards for the technical team.

---

## 3. What the client gets

| Capability | What it means for them |
|---|---|
| **Four algorithms** | Fixed window, sliding window, token bucket, leaky bucket, chosen per rule |
| **Rules at runtime** | Create, edit, enable/disable, delete from the dashboard; every change is versioned and written to an **audit log** (who, what, before/after) |
| **Overrides** | Different limits for a specific customer (`key:partner_acme`) or a plan (`tier:enterprise`) without a separate rule |
| **A simulator** | Try a rule on synthetic traffic *before* saving it, using the real code |
| **Safe failure** | Per-rule fail-open or fail-closed, a local fallback limiter, and a circuit breaker so a sick Redis is not hammered |
| **Live visibility** | Decisions per second, p50/p99 latency, top throttled clients, plus Grafana dashboards |
| **Access control** | Separate keys for checking (CHECK) and administering (ADMIN); keys are shown once, revocable instantly; dashboard login with brute-force protection |
| **Two SDKs and a plain HTTP API** | Node/Express, Spring Boot, or anything that can POST JSON |
| **A tested core** | 150 automated tests on the limiter (real Redis and Postgres in containers), property-based tests that try thousands of random traffic patterns, and chaos tests that really stop Redis |

---

## 4. Before the demo: set-up and pre-flight

### 4.1 Requirements

Docker Desktop, Node 22 with pnpm 11, [k6](https://k6.io), and about 8 GB of free RAM. (JDK 21 only if you run the limiter outside Docker.)

### 4.2 Start everything (10 minutes before)

```bash
pnpm install
pnpm stack:up                         # builds and starts everything in Docker (first run: several minutes)
deploy/demo/seed.sh                   # creates 5 rules and 3 keys; saves a CHECK key to deploy/demo/.check-key
```

`stack:up` starts Redis, Postgres, the limiter, the aggregator, the dashboard, Prometheus and Grafana. Every port is bound to `127.0.0.1` only.

### 4.3 Pre-flight checklist

Run through this 5 minutes before the client joins.

| Check | How | Expect |
|---|---|---|
| Dashboard is up | http://localhost:3000 | Login page |
| Sign in | password `admin` | Live traffic page with four **green** status dots: Limiter, Redis, Circuit, Aggregator |
| Rules exist | **Rules** tab | 5 rules: `public-api`, `login`, `uploads`, `search`, `payments-webhook` |
| Grafana is up | http://localhost:3001 → dashboard *ThrottleKit - Service health* | Panels (empty until traffic runs) |
| Traffic works | start the load (next step) | Live chart rises within 2 seconds |

Start the background load in a separate terminal and leave it running for the whole demo:

```bash
k6 run -e API_KEY=$(cat deploy/demo/.check-key) -e DURATION=30m deploy/k6/demo-full.js
```

**Open these browser tabs, in this order:** (1) Dashboard → Live, (2) Dashboard → Rules, (3) Grafana → Service health, (4) a terminal with the commands from §8.

### 4.4 Credentials (development defaults)

| What | Value |
|---|---|
| Dashboard | http://localhost:3000, password `admin` |
| Grafana | http://localhost:3001, anonymous viewer; `admin` / `admin` to edit |
| Admin API key | `tk_dev_admin_change_me` |
| CHECK key | in `deploy/demo/.check-key` |

*These are development defaults. Never reuse them anywhere a client can reach; [HANDOVER.md](HANDOVER.md) §5 lists what to change for production.*

---

## 5. The 20-minute demo script

Each act has **Say** (the story), **Do** (what to click or type), **See** (what appears) and, where useful, **If asked**.

### Act 1 — The problem (3 min)

**Say.** "Imagine your API allows 100 requests a minute per customer, and you run five servers. How do you make sure a customer can't get 500? Most first attempts read a counter, compare it, and write it back. With several servers, two can read the same number at the same instant and both say yes."

**Do.** Show this diagram, then this one:

![Naive limiter: check, then act](diagrams/race-naive.png)

![ThrottleKit: one atomic step](diagrams/race-lua.png)

**Say.** "We tested it. A naive limiter, hit with 1,000 simultaneous requests at a limit of 100, let through 490, 510, 636 and 549 in four runs. ThrottleKit lets through exactly 100, every time, because the whole check happens as one step inside Redis."

**If asked "can I see that test?"** It is `NaiveLimiterRaceTest` and `AtomicAlgorithmsRaceTest` in `apps/limiter-service`; they run in the normal build.

### Act 2 — Live traffic (3 min)

**Do.** Switch to the dashboard **Live** tab (load is running).

![Live traffic](screenshots/dashboard-live.png)

**Say / point at:**
- "This is every decision, per second, for the last 15 minutes. Blue is allowed, orange is throttled. About 1,000 a second right now, 150 throttled."
- "These four status dots are the health of the system: the limiter, Redis, the circuit breaker, the aggregator."
- "Decision latency: half a millisecond at the median, 2 ms at the 99th percentile. That is what your apps pay to ask."
- "And here is *who* is being throttled: these four are scrapers hammering the public API. Their share is over 80% of all throttling. This is how you find an abuser in seconds."

**Do.** Switch to the Grafana tab.

![Grafana: service health](screenshots/grafana-service-health.png)

**Say.** "For the technical team, the same data in Grafana: rates, latency, Redis script latency, the circuit breaker, even how far behind the analytics pipeline is. It is provisioned automatically."

### Act 3 — Change a rule, live (3 min)

**Say.** "Now the part operators care about: you don't deploy to change a limit."

**Do.** **Rules** tab → click `public-api`.

![Rules](screenshots/dashboard-rules.png)

- Point out the columns: algorithm, limit, **what happens if Redis fails**, number of overrides, version.
- Change the limit from `120` to `60` → **Save rule**.
- Go back to **Live**: within a second or two the orange (throttled) line rises.

**Say.** "No restart. The change was saved, versioned, and announced to every server; each one refreshed its copy. The target is under one second, and it is tested with two real servers."

**Do.** Re-open `public-api` and scroll to **History**.

**See.** A new row: *Updated · bootstrap-admin · limitCount: 120 → 60*.

**Say.** "Every change is in the audit log: who, when, and exactly what changed. And if two people edit the same rule at the same time, the second save is refused instead of silently overwriting the first."

**Do (optional).** Show the **overrides** on `public-api`: `tier:enterprise` gets 1,000 a minute, `key:partner_acme` gets 500. "Special customers, same rule."

### Act 4 — The boundary attack, and the simulator (3 min)

**Say.** "Here's the loophole I mentioned. 'Per minute' can mean the clock minute. Watch what a clever client can do. This is the simulator: it runs the real limiter code on synthetic traffic, saves nothing, and lets you see a rule's behaviour before you commit to it."

**Do.** On the `public-api` rule page: set the algorithm to **Fixed window**, limit **10** per **10** seconds; in the simulator choose **Boundary attack** → **Run**.

![Simulator: fixed window](screenshots/dashboard-rule-editor.png)

**See.** **20 allowed**, 10 blocked: twice the limit of 10. The blue bars show requests squeezed in on both sides of a window edge.

**Do.** Change the algorithm to **Sliding window** → **Run** (the numbers are still unsaved).

![Simulator: sliding window](screenshots/dashboard-simulator-sliding.png)

**See.** **10 allowed**, 20 blocked: the attack is defeated. *Do not click Save*; press **Cancel**.

**Say.** "Same traffic, same limit. The sliding window doesn't reset on the clock, so there's no edge to exploit. That's why it's our recommended default."

![The same traffic through all four algorithms](diagrams/algo-compare.png)

**If asked "what about bursts for real users?"** → token bucket: "10 now, then 1 a second". See [ALGORITHMS.md §3](ALGORITHMS.md#3-choosing-an-algorithm).

### Act 5 — Redis goes down (4 min) — the strongest moment

**Say.** "Everything depends on Redis for counting. So what happens when Redis dies? Each rule decides. `public-api` is *fail-open*: keep serving. `login` is *fail-closed*: if we can't count login attempts, we block rather than let anyone guess passwords unprotected."

**Do.** In the terminal, confirm normal behaviour first:

```bash
curl -s -X POST localhost:8080/v1/check -H "Authorization: Bearer $(cat deploy/demo/.check-key)" \
  -H 'Content-Type: application/json' -d '{"ruleId":"login","identity":"demo-user"}'
# {"allowed":true,"limit":10,"remaining":9,...,"degraded":false}
```

**Do.** Stop Redis:

```bash
docker compose -f deploy/docker-compose.yml stop redis
```

**See (within about 10 seconds on the Live tab: the health status refreshes every 10 s, the figures every 5 s).** The **Redis** and **Circuit** dots turn red and a **Degraded** figure appears. Traffic keeps flowing for `public-api`.

**Do.** Ask the two rules:

```bash
for rule in public-api login; do
  curl -s -X POST localhost:8080/v1/check -H "Authorization: Bearer $(cat deploy/demo/.check-key)" \
    -H 'Content-Type: application/json' -d "{\"ruleId\":\"$rule\",\"identity\":\"demo-user\"}"; echo
done
# public-api → {"allowed":true,...,"degraded":true}                      keeps serving, limited locally
# login      → {"allowed":false,...,"retryAfterMs":1000,"degraded":true} blocks, tells the caller to retry
```

![Failure handling](diagrams/failure-handling.png)

**Say.** "`degraded: true` tells the caller this answer didn't come from Redis. For `public-api`, each server now limits locally, using its share of the limit, so five servers still roughly respect it. And notice the system isn't hammering a dead Redis: a circuit breaker stops the calls and retries gently."

![Circuit breaker](diagrams/circuit-breaker.png)

**Do.** Bring Redis back:

```bash
docker compose -f deploy/docker-compose.yml start redis
```

**See.** Within about 5 seconds `degraded` disappears from the answers, and the dots go green on their next refresh (up to 10 s). No restart, no operator action.

**Say.** "That is tested automatically: the test stops a real Redis, checks both behaviours, starts it again, and checks recovery."

### Act 6 — Safety: keys, login, audit (2 min)

**Do.** **Keys** tab.

![Keys](screenshots/dashboard-keys.png)

**Say / point at:**
- "Apps use *CHECK* keys, which can only ask 'may this pass?'. Admin keys can change rules, and only the dashboard server holds one: **your browser never sees it**."
- Create a key → "the full secret is shown **once**, here, and never again. We only store a hash."
- Click **Revoke** on one → "and it stops working on every server immediately, not after some cache expires."

**Do (optional).** Open the login page in a private window and enter a wrong password six times.

![Login](screenshots/dashboard-login.png)

**See.** After 5 wrong attempts: "Too many attempts. Try again in N minutes." Even the correct password is refused until the window passes.

**Do.** **Settings** tab.

![Settings](screenshots/dashboard-settings.png)

**Say.** "Connection health for each component, and which key and login mode are in use."

### Act 7 — Add it to an app (2 min)

**Say.** "How much work is this for your team? For an Express app, this."

```ts
import { throttle } from "@yourscope/throttlekit-node";

app.use(throttle({
  baseUrl: "https://ratelimit.internal",
  apiKey: process.env.THROTTLEKIT_KEY,        // a CHECK key
  ruleId: "public-api",
  identify: (req) => req.header("x-api-key") ?? req.ip,
  onError: "fail-open",                        // if ThrottleKit itself is unreachable
}));
```

**And for Spring Boot:**

```java
@RateLimit(rule = "payments-strict", key = "#request.getHeader('X-Api-Key')")
@PostMapping("/payments")
public Payment pay(@RequestBody PaymentRequest body) { ... }
```

**Do (optional, live).** Start the Express demo and hit it with curl:

```bash
THROTTLEKIT_KEY=$(cat deploy/demo/.check-key) THROTTLEKIT_RULE=login pnpm --filter @throttlekit/express-demo start
for i in $(seq 1 12); do curl -s -o /dev/null -D - localhost:3002/orders | grep -E "HTTP|RateLimit-|Retry-After"; done
```

**See.** `200` with `X-RateLimit-Remaining` counting down, then `429 Too Many Requests` with `Retry-After`.

**Say.** "Blocked callers get a standard 429 with a Retry-After header, so well-behaved clients back off on their own. And there's a second policy, in the SDK: if the *limiter* can't be reached, you choose whether your app fails open or closed."

**Close.** "That's the whole system: correct under concurrency, editable live, safe when things break, and visible. Questions?"

---

## 6. Questions clients ask, with answers

**How fast is it? Will it slow my API down?**
The decision takes about **0.5 ms at the median and 2 ms at the 99th percentile** inside the service (Grafana and the live view show it). From your app, add the network round trip: sub-millisecond in the same data centre. The SDK keeps connections alive and times out at 50 ms by default, so a slow limiter can never hold your API hostage.

**How many requests can it handle?**
Measured on a development laptop, with Redis in Docker Desktop and the load generator on the same machine: **about 10,000 checks per second per limiter node with a 99th-percentile latency of 22–39 ms and no failures; 12,500 per second with 99.8% of checks answered by Redis** (the rest shed by design). That is a conservative floor for a laptop. Production hardware with Redis on a real network is faster, and you can add limiter nodes. See [benchmarks.md](notes/benchmarks.md) for the method and the honest limits.

**What if Redis goes down?**
Act 5. Each rule chooses fail-open (serve, limited locally) or fail-closed (block). The service keeps starting and answering; it recovers by itself.

**What if the limiter service itself goes down?**
That is the SDK's second policy, `onError`: your app can fail open (let traffic through) or fail closed (503), with a 50 ms timeout and no retries so it never adds latency. Run at least two limiter nodes behind a load balancer; they share all state through Redis and Postgres.

**Is it accurate across many servers?**
Yes: that is the whole point. Counters live in one place, and every check is one atomic step. Between algorithms, the buckets are exact and the sliding window is an estimate that is within the limit per window.

**Can we have different limits for different customers?**
Yes: **overrides** per customer (`key:…`) or per plan (`tier:…`), resolved most-specific first.

**What identifies a caller?**
Whatever you choose: an API key, a user id, an IP address. If an identity is longer than 128 characters or has unusual characters, the SDKs hash it, so any header value works.

**Where is customer data stored? Is anything personal kept?**
Counters (per identity, with an expiry) are in Redis. Rules, keys (hashed) and the audit log are in Postgres. The live analytics keep the last 15 minutes in memory. Identities you send appear in the "top throttled" view; if they are personal (emails, IPs), send them hashed (the SDKs can).

**Does it work with Kubernetes, the cloud, our CI?**
It is three containers plus Redis and Postgres, and each has a health probe (`/actuator/health/readiness`). A node reports ready only after warming itself up, so a load balancer never sends traffic to a cold node. There is no Helm chart yet; see [HANDOVER.md](HANDOVER.md) §10.

**Can we use our own login (SSO)?**
Not yet: the dashboard has one admin password with brute-force protection. SSO (OIDC) is on the roadmap. The API itself uses service keys.

**What does it cost to run?**
Small: Redis memory is about **170 MB per million active identities** (measured, §"Memory" in [ALGORITHMS.md](ALGORITHMS.md#12-memory)), and a limiter node runs in a few hundred MB.

**Can we add our own algorithm?**
Yes. A new algorithm is one Lua script, one small Java class and a database constraint. The steps are in [ALGORITHMS.md §15](ALGORITHMS.md#15-adding-a-fifth-algorithm).

**How do we know it keeps working after changes?**
150 automated tests on the limiter alone, run against real Redis and Postgres; property-based tests that generate thousands of random traffic timelines and check the limits hold; chaos tests that stop Redis. All of it runs in the normal build.

---

## 7. If something goes wrong during the demo

| Symptom | Likely cause | Fix |
|---|---|---|
| Live chart is empty | The k6 load isn't running, or the aggregator is down | Restart k6; check the **Aggregator** status; `docker compose … logs aggregator` |
| A status dot is red before you stopped Redis | A service is still starting | Wait 20 s; **Settings** shows which one |
| "Could not load rules from the limiter" | Wrong admin key in `TK_ADMIN_KEY`, or the limiter is down | `curl localhost:8081/actuator/health/readiness` |
| Can't sign in | Wrong password, or you hit the attempt limit | Password is `admin`; wait up to 15 min, or restart the dashboard container (the counter is in memory) |
| Redis won't come back after the demo | The container name differs | `docker compose -f deploy/docker-compose.yml start redis` |
| The red line did not rise after changing a limit | The load only hits `public-api` for a few identities; lower the limit more (e.g. to `20`) | Edit again |
| You want to start over | | `pnpm stack:down` (wipes data) → `pnpm stack:up` → `deploy/demo/seed.sh` |

---

## 8. Cheat sheet

| Task | Command / URL |
|---|---|
| Start / stop everything | `pnpm stack:up` / `pnpm stack:down` (down **wipes** the database) |
| Seed demo data | `deploy/demo/seed.sh` |
| Background load | `k6 run -e API_KEY=$(cat deploy/demo/.check-key) -e DURATION=30m deploy/k6/demo-full.js` |
| Stop / start Redis | `docker compose -f deploy/docker-compose.yml stop redis` / `… start redis` |
| One check | `curl -s -X POST localhost:8080/v1/check -H "Authorization: Bearer $(cat deploy/demo/.check-key)" -H 'Content-Type: application/json' -d '{"ruleId":"login","identity":"demo-user"}'` |
| Dashboard / Grafana / Prometheus | http://localhost:3000 · :3001 · :9090 |
| Limiter health | http://localhost:8081/actuator/health |
| A real boundary-burst against a fixed-window rule | `k6 run -e RULE_ID=<rule> -e API_KEY=… deploy/k6/boundary-burst.js` |
| Slides' diagrams | `docs/diagrams/*.png` |
