# ThrottleKit — Product Documentation

> **Distributed rate limiting as a service.**
> Self-hosted, configured from a dashboard, used through a one-line middleware.

| | |
|---|---|
| **Status** | Phases 0–8 done: limiter, SDKs, aggregator, dashboard, hardening and the move to Spring Boot 4.2. Still open: a few benchmarks, the SDK token-reservation experiment, enabling CI (§20, §23) |
| **Repo type** | Monorepo (Java + TypeScript) |
| **Core stack** | Spring Boot 4.2 (Java 21, Maven) · Redis 7 + Lua · PostgreSQL 16 · Node.js (TypeScript) · Next.js · React |
| **Estimated build time** | 4–5 weeks at 6–8 hours/week |
| **Related documents** | [README](../README.md) (repository tour) · [ALGORITHMS.md](ALGORITHMS.md) · [DEMO.md](DEMO.md) · [HANDOVER.md](HANDOVER.md) · [benchmarks.md](notes/benchmarks.md) · [design.md](notes/design.md) |

---

## Table of contents

1. [What is ThrottleKit?](#1-what-is-throttlekit)
2. [Glossary (read this first)](#2-glossary-read-this-first)
3. [Goals, non-goals and success metrics](#3-goals-non-goals-and-success-metrics)
4. [Features by user](#4-features-by-user)
5. [How it works, in plain English](#5-how-it-works-in-plain-english)
6. [Architecture](#6-architecture)
7. [Tech stack](#7-tech-stack)
8. [Monorepo layout](#8-monorepo-layout)
9. [Rate limiting algorithms](#9-rate-limiting-algorithms)
10. [Data model](#10-data-model)
11. [API reference](#11-api-reference)
12. [Client SDKs](#12-client-sdks)
13. [Dashboard](#13-dashboard)
14. [Failure handling](#14-failure-handling)
15. [Security](#15-security)
16. [Observability](#16-observability)
17. [Configuration reference](#17-configuration-reference)
18. [Local development](#18-local-development)
19. [Testing strategy](#19-testing-strategy)
20. [Build roadmap](#20-build-roadmap)
21. [Benchmarks](#21-benchmarks)
22. [Design decisions](#22-design-decisions)
23. [Future work](#23-future-work)
24. [References](#24-references)

---

## 1. What is ThrottleKit?

### 1.1 The problem

Every public API needs rate limiting. Most teams get it wrong in the same few ways:

| Common approach | Why it breaks |
|---|---|
| In-memory counter in each server | With 3 servers, a "100 req/min" limit becomes 300 req/min, because each server counts separately. |
| Redis `GET` then `INCR` | Race condition. Two requests both read "99", both decide "OK", and both get through. |
| One algorithm for everything | A login endpoint needs to allow short bursts. A payment endpoint needs smooth, steady traffic. One algorithm cannot do both well. |
| Limits hard-coded in app code | Changing a limit means a redeploy. |
| No visibility | Nobody knows who is being throttled, how often, or why. |
| No plan for Redis outages | When Redis goes down the app either crashes or quietly stops limiting. Nobody chose which. |
| Every service writes its own | Same logic, rewritten in Java, Node, Python, each with its own bugs. |

### 1.2 The solution

ThrottleKit is a **standalone service** that answers one question very fast:

> *"Is this caller allowed to make this request right now?"*

Applications ask over HTTP, usually through a thin SDK. ThrottleKit:

- keeps every counter in **Redis**, updated **atomically** with Lua scripts, so it is correct across any number of app servers;
- supports **four algorithms** and lets you pick one per rule;
- stores rules in **PostgreSQL** and lets you change them **at runtime** from a dashboard, with no redeploys;
- has an **explicit failure policy** per rule (fail-open or fail-closed);
- streams every decision to a **live dashboard**.

### 1.3 What using it looks like

**Express app (Node SDK):**

```ts
import express from "express";
import { throttle } from "@yourscope/throttlekit-node";

const app = express();

app.use(
  throttle({
    baseUrl: "http://localhost:8080",
    apiKey: process.env.THROTTLEKIT_KEY!,
    ruleId: "public-api-default",
    identify: (req) => req.header("x-api-key") ?? req.ip,
    onError: "fail-open",
  })
);

app.get("/orders", (_req, res) => res.json({ ok: true }));
```

**Spring Boot app (starter):**

```java
@RestController
public class PaymentController {

    @RateLimit(rule = "payments-strict", key = "#request.getHeader('X-Api-Key')")
    @PostMapping("/payments")
    public ResponseEntity<?> pay(HttpServletRequest request, @RequestBody PaymentRequest body) { ... }
}
```

**What a blocked caller receives:**

```http
HTTP/1.1 429 Too Many Requests
X-RateLimit-Limit: 100
X-RateLimit-Remaining: 0
X-RateLimit-Reset: 1764932460
Retry-After: 12
Content-Type: application/json

{ "error": "rate_limited", "message": "Limit of 100 requests per 60s exceeded", "retryAfterSeconds": 12 }
```

---

## 2. Glossary (read this first)

A few words get used a lot. Getting them straight early prevents most confusion later.

| Term | Meaning | Example |
|---|---|---|
| **Rule** | A named limit with an algorithm and a failure policy. | `public-api-default`: token bucket, 100 per 60 s, fail-open |
| **Rule ID** | The rule's unique, **immutable** name. Used everywhere externally. | `payments-strict` |
| **Identity** | *Who* is being limited. Chosen by the calling app. | An end-user API key, a user ID, an IP address |
| **Cost** | How many units one request uses. Usually `1`. | An expensive export endpoint could cost `10` |
| **Override** | A different limit for a specific identity or tier, inside a rule. | `tier:enterprise` → 500 per 60 s |
| **Attributes** | Optional extra facts sent with a check, used to match overrides. | `{ "tier": "enterprise" }` |
| **Service key** | The secret that a *calling application* uses to authenticate **to ThrottleKit**. It is not the identity. | `tk_live_9f2c...` |
| **Decision** | The answer to one check: allowed or not, plus remaining, reset time, retry-after. | `{ allowed: false, retryAfterMs: 12000 }` |
| **Data plane** | The hot path: `/v1/check` → Redis. High volume, must be fast. | — |
| **Control plane** | Rule and key management: dashboard → admin API → Postgres. Low volume. | — |
| **Fail-open** | If ThrottleKit cannot decide (e.g. Redis down), **allow** the request. | Good for read APIs |
| **Fail-closed** | If ThrottleKit cannot decide, **block** the request. | Good for payments, login |

> **Service key vs identity.** If you remember one thing from this table, remember this. The *service key* says "I am the Orders service, let me ask questions". The *identity* says "the question is about customer `key_8f2a91`".

---

## 3. Goals, non-goals and success metrics

### 3.1 Goals

1. **Correct under concurrency.** It never lets through more than the limit because of a race condition.
2. **Four algorithms:** fixed window (as a baseline), sliding window counter, token bucket, leaky bucket.
3. **Runtime configuration.** Rules can be set per identity, per tier, or per route, and changes take effect without a redeploy.
4. **Fast.** p99 decision latency under **5 ms** at the service and under **10 ms** end-to-end through the SDK.
5. **Standard headers:** `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Reset`, `Retry-After`.
6. **Explicit failure policy** per rule: fail-open or fail-closed.
7. **Live dashboard** with traffic charts, top throttled clients, a rule editor and a traffic simulator.
8. **SDKs:** an npm package with Express middleware, and a Spring Boot starter.

### 3.2 Non-goals

- Not an API gateway (no routing, transformation, or auth for your end users).
- No network-level DDoS protection.
- No billing. ThrottleKit reports usage but does not charge for it.
- No multi-region in v1.

### 3.3 Success metrics (how you know v1 is done)

| Metric | Target | How it is measured |
|---|---|---|
| Over-admission under concurrency | **0** | 1,000 parallel requests against limit 100 → exactly 100 allowed |
| Throughput, single node | **≥ 20,000 decisions/s** | k6 constant-arrival-rate on a laptop |
| p99 latency at service | **< 5 ms** | Micrometer histogram |
| p99 latency via SDK | **< 10 ms** | k6 against an Express demo app |
| Rule change propagation | **< 1 s** to all nodes | Integration test with 2 service instances |
| Redis outage | Behaves as the rule's policy says, recovers by itself | Chaos test (stop Redis container) |

---

## 4. Features by user

### 4.1 Who uses ThrottleKit

| User | What they want |
|---|---|
| **Platform engineer** (runs ThrottleKit) | Deploy it once, see it is healthy, issue service keys. |
| **API developer** (protects an endpoint) | Add a limit in one line, without learning Redis. |
| **Product/ops person** (manages limits) | Change a limit for a customer tier now, without a deploy. |
| **API consumer** (is being limited) | Clear 429 responses that say when to retry. |

### 4.2 User stories

| # | As a… | I want to… | So that… |
|---|---|---|---|
| US-1 | API developer | add one middleware or annotation | my endpoint is rate limited |
| US-2 | API developer | choose fail-open or fail-closed | an outage does what I decided it should |
| US-3 | Ops person | create and edit rules in a UI | I don't need a deploy to change a limit |
| US-4 | Ops person | give the enterprise tier a higher limit | big customers aren't throttled like free users |
| US-5 | Ops person | simulate traffic against a rule before saving | I can see the effect before going live |
| US-6 | Platform engineer | see live allowed/blocked rates and latency | I know the system is healthy |
| US-7 | Platform engineer | see the top throttled clients | I can spot abuse or a misconfigured client |
| US-8 | Platform engineer | create and revoke service keys | only known apps can call ThrottleKit |
| US-9 | API consumer | get standard headers and `Retry-After` | my client can back off correctly |
| US-10 | Anyone | see an audit log of rule changes | I know who changed what and when |

---

## 5. How it works, in plain English

### 5.1 One request, step by step

1. A request reaches your Express or Spring app.
2. The **SDK** works out the identity (for example, the caller's API key) and calls ThrottleKit: *"rule `public-api-default`, identity `key_8f2a91`, cost 1. OK?"*
3. ThrottleKit looks up the rule in its **in-memory cache** (Caffeine). It does not touch Postgres on this path.
4. It runs the right **Lua script** in Redis. The script reads the counter, decides, and writes the new counter **in one atomic step**. No other request can sneak in between the read and the write.
5. ThrottleKit replies with `allowed`, `remaining`, `resetAt` and `retryAfterMs`.
6. The SDK sets the rate-limit headers. It then either passes the request on to your handler or returns **429**.
7. In the background, ThrottleKit drops a small **decision event** onto a Redis Stream. The **aggregator** reads these events and feeds the live dashboard.

### 5.2 Why Lua makes it correct

![Naive GET then INCR: two requests both read 99 and both pass](diagrams/race-naive.png)

![One atomic Lua script: the second request reads 100 and is blocked](diagrams/race-lua.png)

Redis runs one script at a time. While a script is running, nothing else touches the data, so the read, the decision and the write behave as a single operation.

### 5.3 Why rules live in two places

- **Postgres** is the source of truth for rules. It is durable, has an audit trail and supports transactions.
- **Caffeine** (in each limiter node's memory) holds a copy for the hot path, with reads in under a microsecond.
- When a rule changes, the admin API writes to Postgres and then **publishes a message on Redis pub/sub**. Every limiter node receives it and refreshes that rule.

The result is that **the data plane keeps working even if Postgres is down**, because the rules are already in memory.

---

## 6. Architecture

### 6.1 System overview

![ThrottleKit system overview](diagrams/architecture.png)

### 6.2 Components

| Component | Language | Responsibility | Talks to |
|---|---|---|---|
| **Limiter Service** | Java 21 / Spring Boot 4 | Decision API, rule and key admin API, simulator, emits decision events | Redis, Postgres |
| **Aggregator** | TypeScript / Node.js | Consumes the decision stream, keeps rolling stats in memory, serves stats and a live SSE feed | Redis |
| **Dashboard** | TypeScript / Next.js | UI for rules, keys, live traffic and the simulator. Proxies API calls server-side so secrets never reach the browser | Limiter Service, Aggregator |
| **Node SDK** | TypeScript | Express middleware, HTTP client, headers, error policy | Limiter Service |
| **Spring Boot Starter** | Java | `@RateLimit` annotation, AOP aspect, auto-config | Limiter Service |
| **Redis** | — | Counters (data plane), pub/sub for rule changes, stream of decisions | — |
| **PostgreSQL** | — | Rules, overrides, service keys, audit log | — |

### 6.3 Control plane vs data plane

![Control plane vs data plane](diagrams/control-data-plane.png)

**Rule of thumb:** nothing on the data plane may block on the control plane. If Postgres is down, checks keep working from cached rules. If the dashboard is down, nothing else notices.

### 6.4 Request lifecycle (detailed)

![Request lifecycle of POST /v1/check](diagrams/request-lifecycle.png)

> Note: `/v1/check` always returns **HTTP 200** when it made a decision, even if the decision is "blocked". The **SDK** turns a blocked decision into a 429 for the end user. A non-200 from `/v1/check` means ThrottleKit itself had a problem.

### 6.5 Rule change propagation

![Rule change propagation sequence](diagrams/rule-propagation.png)

Pub/sub is fire-and-forget, so a node that is disconnected at that moment will miss the message. Two safety nets cover this:

- **Version check:** a node only replaces its cached rule when the new version is higher.
- **Refresh backstop:** cached rules are *refreshed* in the background every 60 s (`refreshAfterWrite`), so a missed message heals itself within a minute. They are refreshed, not expired: if Postgres is down during a refresh, the last known rule keeps being served, so the data plane survives a Postgres outage.
- **Unknown rules are cached too** (as "not found"), so a caller sending bogus ruleIds can't make every check hit Postgres. Creating the rule publishes `rules.updated`, which replaces the cached miss.
- **The changing node updates itself first**, right after commit, so it's consistent even when Redis pub/sub is down. Measured end to end: a change made on one node is applied on another in **38–62 ms**.

---

## 7. Tech stack

The stack matches the original project guide. Rows marked **(added)** are monorepo or tooling choices that the guide left open.

### 7.1 Runtime

| Layer | Technology | Why |
|---|---|---|
| Limiter service | **Spring Boot 4**, **Java 21** (virtual threads) | High throughput and strong typing on the decision path. Virtual threads let simple blocking code scale. |
| Counters | **Redis 7 + Lua scripts** | Atomic multi-step logic in one round trip |
| Redis client | **Lettuce** (`spring-boot-starter-data-redis`; one shared connection for checks, a small `commons-pool2` pool for the event pipelines) | Non-blocking, `EVALSHA` support, cluster-aware |
| Rule storage | **PostgreSQL 16 + Flyway** (`spring-boot-starter-flyway`) | Durable rules, versioned schema migrations, audit trail |
| Data access | Spring JDBC (`JdbcClient`) **(added)** | A handful of simple tables, so JPA would be overkill |
| Rule cache | **Caffeine** | Sub-microsecond reads on the hot path |
| Cache invalidation | **Redis pub/sub** | Rule changes reach every node |
| Resilience | **Resilience4j 2.4.0** (`resilience4j-spring-boot4`) | Circuit breaker and bulkhead around Redis (the timeout is Lettuce's own) |
| JSON | **Jackson 3** (`tools.jackson`) | The Spring Boot 4 default |
| Metrics | **Micrometer + Prometheus + Grafana** | Standard observability |
| Aggregator | **Node.js (TypeScript)** worker, `ioredis` **(added)** | Consumes the decision stream and powers the live dashboard |
| Dashboard | **Next.js 16 (App Router)**, **React 19**, **Tailwind 4**, **Recharts 3** | Real-time charts and the rule editor |
| Live updates | **Server-Sent Events (SSE)** | Simpler than WebSockets for one-way data |
| Node SDK | **TypeScript**, **`undici` 8** for HTTP, Express 4/5, published to **npm** | Fast keep-alive HTTP, real packaging experience |
| Spring starter | **Spring Boot auto-configuration + AOP** | Annotation-driven usage |

### 7.2 Testing and tooling

| Purpose | Technology |
|---|---|
| Java unit/integration tests | **JUnit 5**, **Testcontainers 2** (real Redis and Postgres), **jqwik 1.9** (property-based tests), Awaitility, Mockito (as a `-javaagent`) |
| TS tests | **Vitest 5** (SDK, aggregator, dashboard) |
| Network fault injection | **Toxiproxy** |
| Load testing | **k6** |
| Profiling | **JFR** |
| Packaging | **Docker** images + **Docker Compose** (`redis:7-alpine`, `postgres:16-alpine`, `toxiproxy:2.12.0`, `prometheus:v3.5.0`, `grafana:12.1.0`; apps on `eclipse-temurin:21` and `node:22-alpine`). A Helm chart is future work |
| JS monorepo **(added)** | **pnpm workspaces + Turborepo** |
| Java monorepo **(added)** | **Maven** multi-module (parent POM + Maven wrapper) |
| SDK build **(added)** | **tsup** (dual ESM + CJS output with `.d.ts`) |
| SDK release **(added)** | **Changesets** (versioning + changelog for npm) |
| API contract **(added)** | **OpenAPI 3.1** spec + `openapi-typescript` for generated TS types |
| CI **(added)** | **GitHub Actions** with path filters (written in `docs/ci/ci.yml`, not yet enabled) |

---

## 8. Monorepo layout

### 8.1 Directory tree

The complete, annotated tree (every folder, and the files that matter) lives in the root **[README](../README.md#repository-layout)**. It is kept in one place so it cannot drift. In short:

| Folder | What lives there |
|---|---|
| `apps/` | Things that run as processes: `limiter-service` (Java), `aggregator` (Node), `dashboard` (Next.js) |
| `packages/` | Libraries: `contracts` (OpenAPI + generated types), `sdk-node`, `spring-boot-starter`, shared `tsconfig` and `eslint-config` |
| `examples/` | One small app per SDK (`express-demo`, `spring-demo`), so each SDK's "done" condition is tested for real |
| `deploy/` | Docker Compose (infra and apps), Prometheus, Grafana dashboards, Toxiproxy, k6 load tests, benchmarks, demo seed |
| `docs/` | This documentation, design notes, diagrams (sources and PNGs), screenshots, the CI workflow |
| `scripts/` | `mvn.mjs` (Maven launcher for Turborepo), `render-diagrams.mjs`, `algo-compare.mjs` |
| `issues/` | Backlog process and the list of problems already fixed |
| repository root | `pom.xml` (Maven parent), `package.json` / `pnpm-workspace.yaml` / `turbo.json` (TypeScript workspace), `.env.example`, wrapper scripts, toolchain pins (`.nvmrc`, `.java-version`) |

![How the parts depend on each other](diagrams/module-dependencies.png)

> This layout differs a little from the flat layout in the original guide. It splits **`apps/`** (things that run) from **`packages/`** (libraries), which is the standard convention for Turborepo and pnpm, and it adds **`examples/`** so each SDK's "done" condition can be tested for real.

### 8.2 How the two build systems fit together

There are two ecosystems, and each gets its own native tool:

![pnpm + Turborepo for TypeScript, Maven for Java](diagrams/build-systems.png)

- The **root `pom.xml`** is the Maven parent and aggregator. It inherits from `spring-boot-starter-parent`, lists the three Java modules, sets Java 21, and pins shared versions (Resilience4j, jqwik). The enforcer plugin stops the build early with a clear message if the JDK is older than 21.
- The **root `package.json`** is the single entry point. `pnpm build` runs Turborepo, which builds the TS packages and also runs Maven through each Java module's wrapper `package.json`.
- Each Java module has a tiny `package.json` whose scripts call `node ../../scripts/mvn.mjs -pl <module> ...`. That script picks `mvnw` or `mvnw.cmd` for the current OS and always runs from the repo root.
- You can always skip Turborepo and use Maven directly, for example `./mvnw verify`.

**Root `pom.xml` (excerpt):**

```xml
<parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>4.2.0</version>
</parent>
<groupId>dev.throttlekit</groupId>
<artifactId>throttlekit-parent</artifactId>
<packaging>pom</packaging>
<modules>
    <module>apps/limiter-service</module>
    <module>packages/spring-boot-starter</module>
    <module>examples/spring-demo</module>
</modules>
<properties>
    <java.version>21</java.version>
</properties>
```

**`pnpm-workspace.yaml`:**

```yaml
packages:
  - "apps/*"
  - "packages/*"
  - "examples/*"
allowBuilds:
  esbuild: true
```

**`turbo.json` (excerpt):**

```json
{
  "tasks": {
    "build": { "dependsOn": ["^build"], "outputs": ["dist/**", ".next/**", "!.next/cache/**", "target/*.jar", "src/generated/**"] },
    "typecheck": { "dependsOn": ["^build"] },
    "test":  { "dependsOn": ["^build"] },
    "lint":  { "dependsOn": ["^build"] },
    "dev":   { "cache": false, "persistent": true }
  }
}
```

**Toolchain versions in the scaffold:**

| Tool | Version | Note |
|---|---|---|
| Java | 21 | Enforced by the root POM |
| Maven | 3.9.12 | Pinned by the wrapper (`.mvn/wrapper/maven-wrapper.properties`) |
| Spring Boot | 4.2.0 | Jackson 3, modular starters. See §22 (D15) and [design.md](notes/design.md#spring-boot-42) |
| Node.js | 22 | `.nvmrc`. The Node SDK itself needs **22.19+** (undici 8) |
| pnpm | 11.23 | `packageManager` field |
| TypeScript | 5.9 | 6.0 isn't yet supported by openapi-typescript |
| ESLint | 9 | eslint-config-next's plugins don't support 10 yet |
| Next.js / React | 16 / 19 | Tailwind 4, Recharts 3 |

### 8.3 The shared contract

`packages/contracts/openapi.yaml` is the **single source of truth** for the HTTP API.

- **TypeScript:** `openapi-typescript` generates `src/generated/api.ts`, which is committed. `src/index.ts` re-exports friendly names (`CheckRequest`, `CheckResponse`, `Rule`, …). The SDK and the dashboard import from `@throttlekit/contracts`.
- **SDK publishing:** the SDK's `tsconfig.json` maps `@throttlekit/contracts` to its source, so `tsup` inlines those types into `dist/index.d.ts`. The published package therefore never depends on the private contracts package.
- **Java:** DTOs are hand-written as `record`s. There is no automated test of the running API against the spec; drift is prevented by generating the TypeScript types from the spec (committed, and checked by the CI `contracts` job once CI is enabled) and by the API tests. A real contract test is future work.

If the API changes, the spec changes first, then both sides follow.

### 8.4 Ports

| Service | Port |
|---|---|
| Limiter Service | 8080 |
| Limiter actuator/metrics | 8081 |
| Spring demo | 8082 |
| Aggregator | 8090 |
| Dashboard | 3000 |
| Grafana | 3001 |
| Express demo | 3002 |
| Prometheus | 9090 |
| Redis | 6379 |
| PostgreSQL | 5432 |
| Toxiproxy API / Redis proxy | 8474 / 26379 |

### 8.5 CI (GitHub Actions)

One workflow with path-filtered jobs, so a dashboard change doesn't run Java tests. The workflow is written (`docs/ci/ci.yml`) but **not yet enabled**: it has to be moved to `.github/workflows/`, and pushing a file there needs a token with the `workflow` scope (see [docs/ci/README.md](ci/README.md)).

| Job | Runs when these change | Steps |
|---|---|---|
| `java` | `pom.xml`, `.mvn/**`, `apps/limiter-service/**`, `packages/spring-boot-starter/**`, `examples/spring-demo/**` | `./mvnw -B verify` (Testcontainers uses Docker on the runner) |
| `node` | TS apps/packages, lockfile, workspace config | `pnpm install --frozen-lockfile && pnpm turbo run lint typecheck test build` (Java modules filtered out) |
| `contracts` | `packages/contracts/**` | Regenerate types and fail if `git diff` is non-empty |
| `docker` | Java or TS sources | `docker compose … build limiter aggregator dashboard`: the three images build as `pnpm stack:up` builds them |
| `release` *(not yet written)* | on `main` with a changeset | `pnpm release` (`changeset publish`) for the npm SDK |

---

## 9. Rate limiting algorithms

> The complete treatment (how each algorithm decides, worked examples, the real scripts, time handling, memory and tests) is **[ALGORITHMS.md](ALGORITHMS.md)**. This section is the summary.

ThrottleKit offers four algorithms, chosen per rule. All four are Lua scripts that Redis runs atomically, so "read, decide, write" cannot be interleaved by another request (the reason the limiter is correct across many servers; see the race diagrams in ALGORITHMS.md §1).

![The same traffic through all four algorithms](diagrams/algo-compare.png)

*Real data: the same synthetic traffic sent through the simulator to each algorithm (limit 10 per 10 s). Note the fixed window letting 20 through the boundary attack.*

### 9.1 What all four have in common

- **A Lua script, loaded once with `SCRIPT LOAD`, run with `EVALSHA`.** On `NOSCRIPT` (after a Redis restart) the service reloads the script and retries once.
- **One Redis HASH per (rule, identity)**, named `rl:{<ruleUuid>:<identity>}:<fw|sw|tb|lb>`.
- **The time comes from Redis `TIME`**, so every limiter node shares one clock. Only the simulator and tests pass their own `now`.
- **The same five return values**: `{ allowed (0|1), remaining, retry_after_ms, reset_after_ms, now_ms }`.
- **A TTL on every key**, so idle identities disappear.
- **Float tolerance** (10⁻⁶) in comparisons, so rounding noise can't reject a request that exactly fits.
- **Time never goes backwards for a key**: if Redis' clock steps back (failover, NTP), a script uses the latest time that key has seen. Without this the fixed window admitted 15 requests in 700 ms at limit 5.
- **`retryAfterMs` is the real wait**: a caller who waits exactly that long is admitted (property-tested for all four).
- **`cost` (1–1000) must fit entirely**; a cost above the most the rule can ever admit is `400 cost_exceeds_limit`.

### 9.2 How rule fields map to algorithm parameters

A rule always has `limit_count` and `window_seconds`. `burst` is optional and only valid for the two buckets.

| Algorithm | Parameter 1 | Parameter 2 | State in the HASH |
|---|---|---|---|
| Fixed window | `limit = limit_count` | `window_ms = window_seconds × 1000` | `win`, `count` |
| Sliding window counter | `limit = limit_count` | `window_ms = window_seconds × 1000` | `win`, `cur`, `prev` |
| Token bucket | `capacity = burst ?? limit_count` | `refill_per_sec = limit_count / window_seconds` | `tokens`, `ts` |
| Leaky bucket | `capacity = burst ?? limit_count` | `leak_per_sec = limit_count / window_seconds` | `level`, `ts` |

### 9.3 Choosing an algorithm

| Algorithm | Bursts? | Smooth output? | State/key | Accuracy | Best for |
|---|---|---|---|---|---|
| **Fixed window** | Yes, up to **2×** at window edges | No | 2 fields | Poor at edges | Internal tools; the baseline that shows the flaw |
| **Sliding window counter** | Limited | Mostly | 3 fields | Very good (estimate) | **General public APIs (the default)** |
| **Token bucket** | Yes, up to `capacity` | No | 2 fields | Exact | User-facing APIs where short bursts are fine |
| **Leaky bucket** | No (with a small `burst`) | Yes | 2 fields | Exact | Protecting a fragile downstream |

Worst case admitted in any period of length `W`: fixed window `2 × limit`; sliding window `limit` per fixed window and `2 × limit` in any window-length span; token and leaky bucket `capacity + rate × W`. These are exactly what the property tests assert (§19.2).

### 9.4 The four algorithms, one paragraph each

- **Fixed window** ([details](ALGORITHMS.md#4-fixed-window)): count requests in fixed clock blocks and reset at the boundary. Cheapest, and the honest baseline: a caller who times requests across the edge gets 2×.
- **Sliding window counter** ([details](ALGORITHMS.md#5-sliding-window-counter)): keep the current and previous block; estimate the last window as `cur + prev × (1 − into/window)`. Three numbers per key, defeats the boundary burst.
- **Token bucket** ([details](ALGORITHMS.md#6-token-bucket)): a bucket of `capacity` tokens refilled lazily at a steady rate; bursts up to capacity, then the steady rate.
- **Leaky bucket (meter variant)** ([details](ALGORITHMS.md#7-leaky-bucket)): water level that drains at a constant rate. In this form it admits the same requests as a token bucket of the same size; the smoothing comes from a small `burst`. A queueing variant is future work (§23).

### 9.5 Java side: the strategy interface

`LuaRateLimitAlgorithm` holds the shared plumbing: build the key (`RedisKeys`), call `LuaScriptExecutor` (`EVALSHA`, with a `SCRIPT LOAD` and one retry on `NOSCRIPT`), and map the 5-value reply into a `Decision`. Each of the four subclasses only supplies its two parameters (§9.2) and the reported limit. `RateLimitAlgorithms` looks implementations up by type and preloads all scripts at startup (best effort, so the service still starts while Redis is down). The numbers come from an `EffectiveLimit` (rule + override resolution), whose `keyScope` is the rule's UUID and whose `maxCost()` is the largest admissible cost. Full file map: [ALGORITHMS.md §11](ALGORITHMS.md#11-the-java-side).

---

## 10. Data model

![Where the data lives](diagrams/data-model.png)

Two stores, with different jobs:

| Store | Holds | Durable? | If lost |
|---|---|---|---|
| **PostgreSQL** (control plane) | Rules, overrides, service keys (hashed), audit log | Yes, back it up | Rules and keys are gone: restore from backup |
| **Redis** (data plane) | Counters, pub/sub channels, the decision stream | **No, by design** (every counter has a TTL of about two windows) | Counters restart from zero: a few windows of leniency, nothing else |

### 10.1 PostgreSQL (control plane)

Created by Flyway migrations in `apps/limiter-service/src/main/resources/db/migration/` (applied on start-up; never edit an applied one).

**`V1__init.sql`**

```sql
-- ThrottleKit control-plane schema. See docs/PRODUCT.md §10.1.

CREATE TABLE rate_rule (
  id              UUID         PRIMARY KEY,
  name            VARCHAR(120) NOT NULL UNIQUE,      -- public ruleId; immutable after creation
  description     TEXT,
  algorithm       VARCHAR(30)  NOT NULL
                  CHECK (algorithm IN ('FIXED_WINDOW','SLIDING_WINDOW','TOKEN_BUCKET','LEAKY_BUCKET')),
  limit_count     INT          NOT NULL CHECK (limit_count > 0),
  window_seconds  INT          NOT NULL CHECK (window_seconds > 0),
  burst           INT          CHECK (burst IS NULL OR burst > 0),
  failure_mode    VARCHAR(12)  NOT NULL DEFAULT 'FAIL_OPEN'
                  CHECK (failure_mode IN ('FAIL_OPEN','FAIL_CLOSED')),
  enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
  version         BIGINT       NOT NULL DEFAULT 1,
  created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
  updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE rule_override (
  id              UUID         PRIMARY KEY,
  rule_id         UUID         NOT NULL REFERENCES rate_rule(id) ON DELETE CASCADE,
  match_value     VARCHAR(200) NOT NULL,             -- 'key:<identity>' or 'tier:<tier>'
  limit_count     INT          NOT NULL CHECK (limit_count > 0),
  window_seconds  INT          NOT NULL CHECK (window_seconds > 0),
  burst           INT          CHECK (burst IS NULL OR burst > 0),
  UNIQUE (rule_id, match_value)
);

CREATE TABLE api_credential (
  id              UUID         PRIMARY KEY,
  name            VARCHAR(120) NOT NULL,
  key_prefix      VARCHAR(16)  NOT NULL,             -- shown in UI, e.g. 'tk_live_9f2c'
  key_hash        VARCHAR(128) NOT NULL UNIQUE,      -- SHA-256 hex; raw key is never stored
  scope           VARCHAR(10)  NOT NULL DEFAULT 'CHECK'
                  CHECK (scope IN ('CHECK','ADMIN')),
  created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
  last_used_at    TIMESTAMPTZ,
  revoked_at      TIMESTAMPTZ
);

CREATE TABLE rule_audit (
  id              BIGSERIAL    PRIMARY KEY,
  rule_id         UUID,
  actor           VARCHAR(120),
  action          VARCHAR(30)  NOT NULL,             -- CREATED | UPDATED | DELETED | ENABLED | DISABLED
  diff            JSONB,
  at              TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_rule_audit_rule_at ON rule_audit (rule_id, at DESC);
```

**`V2__audit_rule_name_index.sql`**

```sql
-- GET /v1/audit?ruleId=<name> filters on the rule NAME stored in the diff (so history stays queryable after a
-- rule is deleted), which the (rule_id, at) index of V1 can't serve: every lookup scanned the whole table.
-- An expression index on exactly that expression, ordered like the query's ORDER BY (issue 006).
CREATE INDEX idx_rule_audit_rule_name_at ON rule_audit ((diff ->> 'rule'), at DESC, id DESC);
```

Notes:

- **`rate_rule.id` (UUID) is internal; `name` is the public, immutable `ruleId`.** The UUID is what Redis keys use (§10.3).
- **`version`** goes up by one on every change and is how nodes decide whether a cached copy is stale. Enabling a rule that is already enabled is a no-op: no version bump, no audit row.
- **`rule_audit`** is append-only. Its `diff` always has `"rule": "<name>"` (so history stays queryable after a rule is deleted, via the V2 index) and, by action:

  | `action` | `diff` |
  |---|---|
  | `CREATED` | `{"rule", "after": {snapshot}}` |
  | `UPDATED` | `{"rule", "<field>": [before, after], …}` for each changed field, camelCase, e.g. `{"rule":"x","limitCount":[100,200]}` |
  | `ENABLED` / `DISABLED` | `{"rule", "enabled": [old, new]}` |
  | `DELETED` | `{"rule", "before": {snapshot}}` |

  A snapshot is `description, algorithm, limitCount, windowSeconds, burst, failureMode, enabled, overrides`. `actor` is the **name of the service key** that made the change.
- **`api_credential.key_prefix`** is what the UI shows (`tk_live_` + 4 characters); only the SHA-256 of the key is stored.

### 10.2 Override resolution

For a check with `identity = "key_8f2a91"` and `attributes = { tier: "enterprise" }`:

![Override resolution order](diagrams/override-resolution.png)

The algorithm and the failure mode always come from the rule. Overrides only change the numbers (`limitCount`, `windowSeconds`, `burst`). Rules:

- A match is `key:<identity>` (identity pattern `[A-Za-z0-9._:@/-]{1,128}`) or `tier:<tier>` (tier pattern `[a-z0-9][a-z0-9_-]{0,63}`), at most 200 characters, **no duplicates** within a rule.
- An override's numbers are validated like the rule's; `burst` is allowed only for the two bucket algorithms.
- At most **10,000 overrides** per rule. They are returned sorted by match.
- Resolution order: **`key:` first, then `tier:`, then the rule's own numbers.**

### 10.3 Redis (data plane)

| Key / channel | Type | Contents | TTL |
|---|---|---|---|
| `rl:{<ruleUuid>:<identity>}:fw` | HASH | `win`, `count` | 2 × window |
| `rl:{<ruleUuid>:<identity>}:sw` | HASH | `win`, `cur`, `prev` | 2 × window |
| `rl:{<ruleUuid>:<identity>}:tb` | HASH | `tokens`, `ts` | 2 × time to refill |
| `rl:{<ruleUuid>:<identity>}:lb` | HASH | `level`, `ts` | 2 × time to drain |
| `sim:{<ruleName>:<uuid>}:<suffix>` | HASH | simulator scratch key | deleted when the run ends |
| `rules.updated` | pub/sub channel | `{"ruleId":"<rule name>","version":8,"deleted":false}` | n/a |
| `keys.revoked` | pub/sub channel | `{"keyHash":"<sha-256 hex>"}`: drops a revoked key from every node's cache at once | n/a |
| `decisions` | STREAM | one entry per decision | capped with `MAXLEN ~ 1000000` |

**Key design notes**

- **Curly braces are a Redis Cluster hash tag.** Only the part inside `{...}` decides which shard a key lives on. Every script touches one key, but using the tag from day one means a future multi-key script (hierarchical limits) will still work on a cluster.
- **The first part is the rule's UUID, not its name.** A rule deleted and created again under the same name gets a new UUID, so it starts with fresh counters instead of inheriting throttled identities.
- **The algorithm suffix** (`:tb`, `:sw`, …) stops a rule that switches algorithm from reading old state in the wrong shape.
- **Identity validation:** 1–128 characters from `[A-Za-z0-9._:@/-]`; anything else is rejected with `400`. The SDKs SHA-256 long or unusual identities before sending them. This caps key size and blocks `{`/`}` injection into the hash tag.
- **Memory:** about 180–250 bytes per key (measured, [ALGORITHMS.md §12](ALGORITHMS.md#12-memory)). Redis runs with `maxmemory-policy volatile-ttl`: every key has a TTL, so the ones closest to expiry are evicted first.

**Decision stream entry** (written in batches, off the request path):

```text
XADD decisions MAXLEN ~ 1000000 *
  rule public-api  id key_8f2a91  ok 0  rem 0  cost 1  lat_us 812  deg 0  node limiter-1  ts 1764932448123
```

`ok` is 1 for allowed, `deg` is 1 for a degraded decision, `lat_us` is the decision time in microseconds, `node` identifies the limiter node.

---

## 11. API reference

All endpoints are JSON over HTTP. Authentication is `Authorization: Bearer <service key>`. The machine-readable contract is `packages/contracts/openapi.yaml` (the single source of truth); this section is the human version.

| Scope | Can call |
|---|---|
| `CHECK` | `POST /v1/check` only |
| `ADMIN` | everything under `/v1/` (it is a **superset** of `CHECK`): `/v1/check`, `/v1/rules…`, `/v1/keys…`, `/v1/audit`, simulate |

Any other `/v1/*` path needs `ADMIN` (a `CHECK` key gets `403`). The management endpoints on port 8081 and the aggregator on 8090 are separate (§15).

**On every response:** `X-Request-Id` (the caller's value if it matches `[A-Za-z0-9._-]{1,64}`, otherwise a generated one), also echoed in error bodies as `requestId`.

### 11.1 `POST /v1/check`: make a decision

**Request**

```json
{
  "ruleId": "public-api-default",
  "identity": "key_8f2a91",
  "cost": 1,
  "attributes": { "tier": "free" }
}
```

| Field | Type | Required | Notes |
|---|---|---|---|
| `ruleId` | string | yes | Rule name: lowercase slug `[a-z0-9][a-z0-9-]{0,119}` |
| `identity` | string | yes | 1–128 chars, `[A-Za-z0-9._:@/-]` |
| `cost` | integer | no (default 1) | 1 – 1000, and no more than the rule's limit (windows) or capacity (buckets) for this identity |
| `attributes.tier` | string | no | Matches `tier:` overrides. Lowercase `[a-z0-9][a-z0-9_-]{0,63}` |

**Unknown JSON fields are rejected** (`400 Unknown field 'x'`), so a typo can't silently be ignored.

**Response `200 OK`**: for **both** allowed and blocked decisions.

```json
{
  "allowed": true,
  "limit": 100,
  "remaining": 63,
  "resetAt": 1764932460,
  "retryAfterMs": 0,
  "ruleVersion": 7,
  "degraded": false
}
```

| Field | Meaning |
|---|---|
| `allowed` | The decision |
| `limit` | Effective limit (after overrides) |
| `remaining` | Units left right now |
| `resetAt` | Unix seconds when the counter fully resets or refills |
| `retryAfterMs` | If blocked, how long to wait. `0` if allowed. A caller who waits exactly this long is admitted |
| `ruleVersion` | Rule version used, useful when debugging propagation |
| `degraded` | `true` if this decision came from the failure policy or the local fallback, not Redis |

**Errors** (every endpoint uses the body shape `{ "error", "message", "requestId" }`)

| Status | `error` | When |
|---|---|---|
| 400 | `invalid_request` | Bad identity or `ruleId`, `cost` out of range, missing fields, unknown field, malformed JSON, bad query parameter or `If-Match` |
| 400 | `cost_exceeds_limit` | `cost` is more than the rule's limit (windows) or capacity (buckets) for this identity, so it could never be admitted. Evaluated after overrides. Retrying won't help |
| 401 | `unauthorized` | Missing `Authorization` header, or an unknown/revoked key (two different messages) |
| 403 | `forbidden` | Key lacks the needed scope |
| 404 | `rule_not_found` | Unknown `ruleId` (`not_found` for an unknown route) |
| 405 / 415 | `method_not_allowed` / `unsupported_media_type` | Wrong HTTP method; body without `Content-Type: application/json` |
| 409 | `rule_disabled` | Rule exists but is disabled (the SDKs treat this as allow) |
| 413 | `payload_too_large` | `Content-Length` over 64 KiB (`throttlekit.http.max-body-size`). A chunked body over the limit is cut off and fails as `400` |
| 500 | `internal_error` | A bug; the `requestId` is in the logs |
| 503 | `service_unavailable` | A backing store (Postgres, on a cold rule cache) is unreachable. **A Redis outage is not a 503**: the rule's failure policy answers with `200` and `degraded: true` (§14) |

Example error:

```json
{ "error": "rule_not_found", "message": "No rule named 'payments-strict2'", "requestId": "b9cf7535b8b14638…" }
```

### 11.2 Rules (admin)

![Life of a rule](diagrams/rule-lifecycle.png)

| Method | Path | Purpose |
|---|---|---|
| `GET` | `/v1/rules` | List rules (with overrides) |
| `GET` | `/v1/rules/{name}` | Get one rule (`ETag`) |
| `POST` | `/v1/rules` | Create (`201`, `Location`, `ETag`) |
| `PUT` | `/v1/rules/{name}` | Replace. Bumps `version`, writes audit, publishes `rules.updated`. The name can't change (`400` if the body's name differs) |
| `PATCH` | `/v1/rules/{name}/enabled` | Body `{ "enabled": true\|false }` |
| `DELETE` | `/v1/rules/{name}` | Delete (`204`). History stays queryable by name |
| `POST` | `/v1/rules/{name}/simulate` | Run a synthetic traffic pattern (§11.5) |
| `GET` | `/v1/audit?ruleId=&limit=` | Audit log, newest first (`limit` 1–500, default 50; `ruleId` is the rule name; entries carry `id, ruleName, actor, action, diff, at`) |

**Create/update body**

```json
{
  "name": "payments-strict",
  "description": "Card payment endpoint",
  "algorithm": "SLIDING_WINDOW",
  "limitCount": 20,
  "windowSeconds": 60,
  "burst": null,
  "failureMode": "FAIL_CLOSED",
  "enabled": true,
  "overrides": [
    { "match": "tier:enterprise", "limitCount": 500, "windowSeconds": 60 }
  ]
}
```

**Validation** (`400 invalid_request` with a message naming the field):

| Field | Rule |
|---|---|
| `name` | Required; lowercase slug `[a-z0-9][a-z0-9-]{0,119}`; unique (`409 rule_exists`) |
| `description` | At most 2,000 characters |
| `algorithm`, `failureMode` | Required. `FIXED_WINDOW` / `SLIDING_WINDOW` / `TOKEN_BUCKET` / `LEAKY_BUCKET`; `FAIL_OPEN` / `FAIL_CLOSED` |
| `limitCount` | At least 1 |
| `windowSeconds` | 1 to 2,678,400 (31 days) |
| `burst` | At least 1, and **only** for `TOKEN_BUCKET` / `LEAKY_BUCKET` |
| `enabled` | Defaults to `true` |
| `overrides` | At most 10,000; see §10.2 |

**Concurrency control.** Responses carry `ETag: "<version>"` (on `GET /rules/{name}`, `POST`, `PUT` and `PATCH enabled`, not on the list or `DELETE`). `PUT` accepts an optional `If-Match` header (`7`, `"7"` and `W/"7"` all work; `*` does not) and returns `412 version_mismatch` if someone else changed the rule first; a non-numeric value is `400`. Without `If-Match` the check is skipped. This prevents two dashboard users silently overwriting each other.

### 11.3 Service keys (admin)

| Method | Path | Purpose |
|---|---|---|
| `GET` | `/v1/keys` | List keys: `id, name, keyPrefix, scope, createdAt, lastUsedAt, revokedAt` (never the secret) |
| `POST` | `/v1/keys` | Create. Body `{ "name": "<1–120 chars>", "scope": "CHECK" \| "ADMIN" }` → `201` with `Location` and the full secret in `key` (`tk_live_` + 43 base62 characters). **Shown once, never again** |
| `POST` | `/v1/keys/{id}/revoke` | Revoke (`204`). Takes effect on every node at once. `404 key_not_found`; `409 key_already_revoked` if revoked twice |

### 11.4 Stats and live stream (aggregator, port 8090)

| Method | Path | Returns |
|---|---|---|
| `GET` | `/stats/summary?window=15m` | `windowSeconds, allowedPerSec, blockedPerSec, degradedPerSec, total, p50Ms, p99Ms` |
| `GET` | `/stats/timeseries?window=15m&step=5s` | Points `{ ts, allowedPerSec, blockedPerSec }` for the live chart |
| `GET` | `/stats/top-throttled?ruleId=&limit=10&window=15m` | Top blocked identities: `identity, rule, blocked, share`. `limit` is clamped to 1–100 |
| `GET` | `/stream` | SSE feed of 1-second rollups (`retry: 2000` first, then `tick` events and a `: keep-alive` comment every 15 s) |
| `GET` | `/health` | `{ status: "ok" \| "degraded", consumer, lag }`. Always open |
| `GET` | `/metrics` | Prometheus text (§16.1). Always open |

`window`/`step` accept `s`, `m`, `h` (`60s`, `15m`, `1h`) or plain seconds. Only `GET` is served (`405` otherwise). With `AGGREGATOR_TOKEN` set, `/stats/*` and `/stream` need `Authorization: Bearer <token>` (`401` + `WWW-Authenticate: Bearer` otherwise).

SSE event example:

```text
event: tick
data: {"ts":1764932448,"allowed":4812,"blocked":137,"degraded":0,"p50Ms":0.8,"p99Ms":3.9,"byRule":{"public-api-default":{"allowed":4100,"blocked":120}}}
```

> The original guide listed `/v1/stats/top-throttled` and `/v1/stream` on the limiter. Here they live in the **aggregator**, the component that actually holds that data, which keeps the limiter focused on decisions. See §22.

### 11.5 Simulator

`POST /v1/rules/{name}/simulate` (ADMIN)

```json
{
  "draft": { "algorithm": "TOKEN_BUCKET", "limitCount": 20, "windowSeconds": 60, "burst": 5 },
  "pattern": { "requests": 30, "overSeconds": 10, "shape": "UNIFORM" }
}
```

| Field | Rule |
|---|---|
| `pattern.requests` | Required, 1–10,000 |
| `pattern.overSeconds` | Positive number, at most 86,400 |
| `pattern.shape` | Optional, default `UNIFORM`: `UNIFORM`, `BURST_START`, `BOUNDARY_ATTACK` or `RANDOM` (a fixed seed, so runs repeat) |
| `draft` | Optional; every field optional and **merged over the saved rule**. Validated like a rule (`400` on bad numbers). A `burst` from the saved rule is dropped if the draft changes the algorithm and gives none |

The simulator runs the **real Lua scripts** against throwaway `sim:` keys (deleted afterwards) and passes a synthetic `now` for each request, so the result is exactly what production would do. Every request costs 1. A disabled rule can still be simulated; an unknown rule is `404`. Overrides are not simulated. Response:

```json
{
  "allowed": 20, "blocked": 10, "firstBlockAt": 21,
  "timeline": [ { "tMs": 0, "allowed": true, "remaining": 19 }, ... ]
}
```

`firstBlockAt` is the **1-based index of the first blocked request** (null if none), not a time. `tMs` is milliseconds from the start of the synthetic run.

---

## 12. Client SDKs

### 12.1 Two different error policies

There are two different "what if it fails?" questions, and it helps to keep them apart:

| Where it fails | Who decides | Setting |
|---|---|---|
| **Redis** fails inside ThrottleKit | The **rule's** `failure_mode` | Set in the dashboard per rule |
| **ThrottleKit itself** is unreachable from your app | The **SDK's** `onError` | Set in your app's code/config |

### 12.2 Node SDK — `@yourscope/throttlekit-node`

**Install**

```bash
pnpm add @yourscope/throttlekit-node
```

**Options**

| Option | Type | Default | Purpose |
|---|---|---|---|
| `baseUrl` | string | — | ThrottleKit URL (a path prefix is kept) |
| `apiKey` | string | — | Service key (scope `CHECK`) |
| `client` | `ThrottleKitClient` | — | Instead of `baseUrl`/`apiKey`: share one connection pool between middlewares |
| `ruleId` | string \| `(req) => string` | — | Rule to apply |
| `identify` | `(req) => string \| undefined` | `req.ip` | How to get the identity. Missing identities share the bucket `"unknown"` |
| `cost` | number \| `(req) => number` | `1` | Units per request |
| `attributes` | `(req) => object` | — | E.g. `{ tier: req.user.plan }` |
| `onError` | `"fail-open"` \| `"fail-closed"` | `"fail-open"` | When ThrottleKit is unreachable |
| `timeoutMs` | number | `50` | Per-check timeout |
| `connections` | number | `64` | Max keep-alive connections to ThrottleKit |
| `headers` | boolean | `true` | Set `X-RateLimit-*` headers |
| `onBlocked` | `(req, res, decision) => void` | sends 429 JSON | Custom block response (`Retry-After` already set) |
| `onLimiterError` | `(error, req) => void` | `console.warn`, max once per 10 s | Told when ThrottleKit couldn't decide |
| `skip` | `(req) => boolean` | — | Don't rate-limit some requests (health checks) |

**Behaviour**

- Uses an `undici` `Pool` with keep-alive, so there is no TCP handshake per request.
- Has a hard timeout of `timeoutMs`. On timeout or network error it applies `onError`.
- **Does not retry** `/v1/check` by default. A retry doubles latency, and the result would be stale by the time it arrives anyway.
- When blocked, it sends `429` with `Retry-After = ceil(retryAfterMs / 1000)`.
- With `onError: "fail-closed"`, it sends `503` with `Retry-After: 1`. The limiter is down, but the caller did not exceed anything.
- `onError` also covers ThrottleKit answering with an error (unknown rule, bad key): fail-open would otherwise hide misconfiguration, so the cause always goes to `onLimiterError`.
- `409 rule_disabled` is treated as **allow**, even with fail-closed: the rule was switched off on purpose.
- Identities ThrottleKit wouldn't accept (over 128 characters, or other characters) are sent as `h:<sha256>`, so any header value works and can't cause a 400.
- The decision is available to handlers as `res.locals.rateLimit`.
- Requires **Node.js 22.19+** (undici 8). Node 20 reached end-of-life in April 2026.

**Reference details** (from the code):

- The middleware is **`throttle()`** (Express 4 and 5); it exposes the client as `limiter.client` (call `await limiter.client.close()` on shutdown). `ClientOptions` throws a `TypeError` if `baseUrl` or `apiKey` is missing or `timeoutMs ≤ 0`; when a `client` is passed, `timeoutMs` and `connections` belong to that client.
- `identify`: a missing **or empty** identity shares the bucket `"unknown"`. Behind a proxy, `req.ip` is the proxy's address unless Express' `trust proxy` is set.
- `cost` must be an integer from **1 to 1000**; otherwise a `TypeError` goes to Express' `next(err)`, as does any exception from `identify`, `cost`, `ruleId`, `skip` or `attributes`. An invalid `onError` value throws at set-up.
- `attributes` returns `{ tier?: string }`; only `tier` is sent.
- A `ThrottleKitError` has `kind`: `"timeout" | "network" | "http" | "invalid_response"` (a 200 without a valid decision counts as an error), plus `status`, `code` and `requestId` when ThrottleKit answered.
- **Default bodies:** blocked → `429` `{ "error": "rate_limited", "message": "Rate limit of N exceeded", "retryAfterSeconds": n }` with `Retry-After = max(1, ceil(retryAfterMs / 1000))`; fail-closed → `503` `{ "error": "limiter_unavailable", "message": "Rate limiting is temporarily unavailable. Try again shortly." }` with `Retry-After: 1` (no `X-RateLimit-*` headers on a 503). `Retry-After` and `X-RateLimit-*` are set before `onBlocked` runs.
- Exports: `throttle`, `ThrottleKitClient` (`check(input, { signal? })`, `close()`, `timeoutMs`), `ThrottleKitError`, `normalizeIdentity`, `retryAfterSeconds`, `DEFAULT_TIMEOUT_MS`, and the types (`ClientOptions`, `CheckInput`, `Decision`, `OnError`, `ThrottleMiddleware`, `ThrottleMiddlewareOptions`, `ThrottleOptions`, `ThrottleKitErrorKind`).
- The example app (`examples/express-demo`) reads `THROTTLEKIT_URL`, `THROTTLEKIT_KEY` (default `tk_dev_check_change_me`), `THROTTLEKIT_RULE` and `EXPRESS_DEMO_PORT` (3002) and skips `/health`.

**Package build:** `tsup` produces `dist/index.js` (ESM), `dist/index.cjs`, `dist/index.d.ts` and `dist/index.d.cts`. `package.json` uses an `exports` map for both module systems. Versioning is handled with **Changesets**.

**Also exported:** a framework-agnostic `ThrottleKitClient` with `check(...)`, so Fastify, Koa or plain Node can use it later.

### 12.3 Spring Boot Starter — `throttlekit-spring-boot-starter`

**Dependency** (Maven)

```xml
<dependency>
    <groupId>dev.throttlekit</groupId>
    <artifactId>throttlekit-spring-boot-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

**Config (`application.yml`)**

```yaml
throttlekit:
  base-url: http://localhost:8080
  api-key: ${THROTTLEKIT_KEY}     # required; CHECK scope
  on-error: fail-open             # fail-open | fail-closed
  timeout: 50ms
```

| Property | Default | Purpose |
|---|---|---|
| `throttlekit.enabled` | `true` | Turn the starter off without removing it |
| `throttlekit.base-url` | `http://localhost:8080` | ThrottleKit URL (a path prefix is kept) |
| `throttlekit.api-key` | — | Service key with `CHECK` scope. **Startup fails without it**, with a message saying how to fix it |
| `throttlekit.on-error` | `fail-open` | When ThrottleKit can't decide |
| `throttlekit.timeout` | `50ms` | Per-check timeout |
| `throttlekit.connect-timeout` | `1s` | TCP connect timeout |
| `throttlekit.headers` | `true` | Set `X-RateLimit-*` headers |
| `throttlekit.warm-up` | `true` | Warm the client up during startup, before the web server accepts requests (see below) |

**Usage**

```java
@RateLimit(rule = "payments-strict", key = "#request.getHeader('X-Api-Key')")
@PostMapping("/payments")
public Payment pay(@RequestBody PaymentRequest body) { ... }

@RateLimit(rule = "exports", key = "#customerId", cost = 5, tier = "#request.getHeader('X-Plan')")
@GetMapping("/customers/{customerId}/export")
public Export export(@PathVariable String customerId) { ... }
```

- `key` and `tier` are SpEL. Method parameters are available by name, and `#request` is **always** the current `HttpServletRequest`, even if the method doesn't take it. An empty `key` means the client's IP. A null or empty result shares the bucket `"unknown"`.
- `@RateLimit` can go on a **controller class** to cover every handler; a method-level annotation wins.
- The decision is on the request as attribute `throttlekit.decision` (`RateLimitAspect.DECISION_ATTRIBUTE`).

**Behaviour** (the same as the Node SDK, §12.2)

| Situation | Response |
|---|---|
| Allowed | Handler runs; `X-RateLimit-*` headers set |
| Blocked | `429` + `Retry-After`, JSON `{ error: "rate_limited", message, retryAfterSeconds }` |
| Rule disabled in ThrottleKit | Handler runs |
| ThrottleKit unreachable, slow, or answering with an error | `on-error`: fail-open runs the handler; fail-closed answers `503` + `Retry-After: 1`. The cause goes to the `ThrottleKitErrorListener` (default: WARN log at most every 10 s) |
| Broken SpEL expression | An application bug: the request fails, ThrottleKit isn't called |

- Identities ThrottleKit wouldn't accept are sent as `h:<sha256>`, **byte-for-byte the same as the Node SDK** (checked), so one person maps to one bucket whichever SDK an app uses.
- The 429/503 handler runs **before** the application's own `@ControllerAdvice`, so a catch-all `@ExceptionHandler(Exception.class)` can't turn a 429 into a 500.
- **Warm-up:** on a freshly started JVM the first call to ThrottleKit takes ~100 ms (class loading, new connection), which exceeds the 50 ms timeout, so the first protected request would go through unlimited. During startup, *before* the web server starts, the starter sends one throwaway check (`{}`, which ThrottleKit answers with 400 and doesn't count). Measured: the first request sent the instant Tomcat started got a real decision on 3 of 3 cold starts.

**How it works**

- `ThrottleKitAutoConfiguration` is registered in `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`.
- Beans, each replaceable by defining your own: `ThrottleKitClient` (`RestClient` on the JDK `HttpClient`, HTTP/1.1 keep-alive, no retries), `RateLimitAspect`, `ThrottleKitErrorListener`, `RateLimitExceptionHandler`.
- To use argument names in SpEL (`#customerId`), compile with `-parameters` (`spring-boot-starter-parent` does this by default).

**Reference details** (from the code):

| `@RateLimit` attribute | Default | Notes |
|---|---|---|
| `rule` | required | The rule name |
| `key` | `""` | SpEL; empty means the client's `getRemoteAddr()` |
| `cost` | `1` | 1–1000, otherwise an `IllegalStateException` |
| `tier` | `""` | SpEL; an empty result isn't sent |

It applies to methods or classes. With no servlet request (a non-web caller), the identity is `"unknown"`.

- **Exceptions:** `RateLimitExceededException(rule, decision)` ("Rate limit of N exceeded", mapped to `429`), `ThrottleKitUnavailableException` (mapped to `503`), `ThrottleKitException` (with `code()`; `rule_disabled` is checked on it). `ThrottleKitErrorListener` is a `@FunctionalInterface` `onError(ThrottleKitException, String rule)`; the default `rateLimitedLog()` logs a WARN at most once per 10 s with "(N similar errors suppressed)".
- **Conditions:** the auto-configuration needs `RestClient` on the classpath and `throttlekit.enabled` (default true); `RateLimitExceptionHandler` is registered only in a servlet web application; the warm-up bean is conditional on `throttlekit.warm-up` (default true) and is a `SmartLifecycle` at phase 0 (before the web server); the other beans are replaceable with `@ConditionalOnMissingBean`.
- `on-error` binds as `fail-open` or `fail-closed`. The client forces HTTP/1.1; its `warmUp()` posts `{}` and ignores any failure. The demo (`examples/spring-demo`, port 8082) reads `THROTTLEKIT_URL` and `THROTTLEKIT_KEY`.

**Publishing:** `./mvnw -pl packages/spring-boot-starter -am install` puts it in Maven Local. For GitHub Packages, add a `distributionManagement` repository `https://maven.pkg.github.com/<owner>/<repo>` and a token with `write:packages` in `~/.m2/settings.xml`, then `./mvnw -pl packages/spring-boot-starter -am deploy`.

---

## 13. Dashboard

A Next.js 16 (App Router) app for operators. Four pages behind an optional password login. The screenshots below show the real UI with sample data that mirrors the demo set-up (`deploy/demo/seed.sh` + `deploy/k6/demo-full.js`); they are not measurements.

### 13.1 Pages

| Route | Purpose | Data source |
|---|---|---|
| `/login` | Password sign-in (only when `DASHBOARD_PASSWORD` is set) | Server action |
| `/` (Live) | Live chart, decisions/s, p50/p99, service health, top throttled clients | Aggregator SSE + `/stats/*`, `/api/health` |
| `/rules` | Rules table with enable/disable and **New rule** | `GET /v1/rules` |
| `/rules/new`, `/rules/[name]` | Rule editor + simulator + history | `/v1/rules`, `/simulate`, `/v1/audit` |
| `/keys` | Create/revoke service keys (full key shown once) | `/v1/keys` |
| `/settings` | Connection health and configuration summary | actuator health, aggregator health |

Navigation: **Live · Rules · Keys · Settings** (and **Sign out** when login is on). They sit in a sidebar, or in a header on small screens. When login is off, every page shows an amber "Login is off" notice there. The theme is light or dark, following the operating system.

### 13.2 Login

![Login](screenshots/dashboard-login.png)

A single admin password (`DASHBOARD_PASSWORD`). A wrong password waits 500 ms and says "Wrong password". **Guesses are limited** to 5 failures per client and 30 in total per 15 minutes, counting guesses still being checked, so parallel guesses can't all get through (message: "Too many attempts. Try again in N minutes."; a correct password clears that client's failures; the client is the first `X-Forwarded-For` entry, else `X-Real-IP`, else "unknown"). The counters are in memory, per dashboard instance. With `DASHBOARD_PASSWORD` empty the login page redirects to `/` and there is no authentication at all: local development only.

### 13.3 Live view

![Live traffic](screenshots/dashboard-live.png)

- **Chart:** loads the last 15 minutes from `/stats/timeseries?window=900s&step=1s`, then adds one point per second from the SSE `tick` (a tick not newer than the last point is dropped). The status says **Live** or **Reconnecting**; the browser reconnects by itself. If the aggregator is down, `/api/stream` answers `503 aggregator stream unavailable`.
- **Figures:** *Allowed* and *Throttled* per second (10 s average), *Latency p50* and *Latency p99* over 60 s in ms, and *Degraded (failure policy)*, which appears only when `degradedPerSec > 0`. They refresh every 5 s.
- **Service health:** *Limiter, Redis, Circuit, Aggregator*, from `/api/health` (every 10 s). A 503 from the limiter's actuator still counts as "limiter up" (it only means a component is degraded).
- **Top throttled clients · last 15 min:** identity (truncated to 24 characters, full text on hover), rule, blocked count, and share with a bar. Filterable by rule (the filter lists every rule); an empty list says "Nobody has been throttled in the last 15 minutes." Data comes from per-minute heavy-hitter sketches (Space-Saving, bounded memory).

### 13.4 Rules and the rule editor

![Rules](screenshots/dashboard-rules.png)

The list shows name (a link to the editor), algorithm, limit as `count / window`, burst, **On Redis failure**, number of overrides, `vN`, and an **Enabled** switch that takes effect in one click. Errors read "Could not load rules from the limiter (HTTP n)"; an empty list says "No rules yet".

![Rule editor and simulator](screenshots/dashboard-rule-editor.png)

*Here the `public-api` draft is switched to a fixed window of 10 per 10 s and a boundary attack is simulated: **20** requests get through, twice the limit. The same draft as a sliding window lets 10 through:*

![The same attack against a sliding window](screenshots/dashboard-simulator-sliding.png)

- **Fields:** Name (only when creating; it can't be changed later), Description, Algorithm (default Sliding window), Limit and window (default 100 per 60 s), Burst (only for token/leaky bucket; empty means the limit), On Redis failure (*Fail-open (limit locally)* or *Fail-closed (block)*), Enabled, and **Overrides** (`key:<identity>` or `tier:<tier>` with their own numbers; identity overrides win over tier).
- **Saving** sends `If-Match`, so a stale edit shows the 412 message instead of overwriting; after saving, the page returns to `/rules`. **Delete** asks for confirmation ("Apps using it will get rule_not_found").
- **Simulator:** requests (default 30) over seconds (default 10), with shapes Uniform, Burst at start, Boundary attack and Random. It previews the form's **unsaved** algorithm and numbers (`draft`; overrides are not simulated) using the real Lua scripts and synthetic time, and shows a chart (a bar for what remains after each allowed request, a dot for each blocked one) with **Allowed**, **Blocked** and **First block at #n**. A new rule must be saved once before it can be simulated.
- **History** (rule pages only): the last 20 audit entries (`/v1/audit?ruleId=<name>&limit=20`) with When, Who, Action and Change. The change column shows a diff for `UPDATED` entries (e.g. `limitCount: 100 → 120`).

### 13.5 Keys

![Keys](screenshots/dashboard-keys.png)

Create a key with a name and a scope (**CHECK** or **ADMIN**). The secret appears once in a banner ("Copy this key now. It won't be shown again.") with a **Copy** button. The table shows Name, key prefix, Scope, Created, Last used ("never" if unused), Status and **Revoke** (with a confirmation: "Apps using it get 401 immediately."). Revoked rows are dimmed.

### 13.6 Settings

![Settings](screenshots/dashboard-settings.png)

A table of: *Limiter API* (`LIMITER_URL`), *Limiter health* (the management port's `/actuator/health`), *Aggregator* (its `/health`), the **admin key** (first 12 characters, or "not set (TK_ADMIN_KEY)" with a "missing" status), the **login mode** (password, or "off: anyone who can reach this page is admin"), and a link to Grafana (`GRAFANA_URL`).

### 13.7 How the dashboard talks to the backend

![Who holds which secret](diagrams/security-boundaries.png)

- The browser **never** holds a service key. Pages call Next.js **route handlers** (`app/api/...`) that run on the server and add the `ADMIN` key from `TK_ADMIN_KEY`. The proxy forwards only `content-type`, `etag`, `location`, `retry-after` and `x-request-id`, times out after 10 s, and answers `502 upstream_unavailable` if the backend is unreachable. Stats calls are limited to `summary`, `timeseries` and `top-throttled`, and carry `AGGREGATOR_TOKEN` when set.
- The live feed works the same way: `app/api/stream/route.ts` opens the aggregator's SSE and pipes it to the browser.
- **Session:** after a correct password the server sets the cookie `tk_session`: `<expiresAtMs>.<HMAC-SHA256 base64url>`, HttpOnly, `SameSite=Strict`, valid for 12 hours, signed with `SESSION_SECRET` (at least 16 characters; required whenever a password is set). `SESSION_COOKIE_SECURE=true` adds the `Secure` flag behind HTTPS. Sign out is a `POST` to `/api/logout` (deletes the cookie, redirects to `/login`).
- Every `/api/*` route except `/api/logout` checks the session and answers `401` without one; server-rendered pages redirect to `/login`.
- **Security headers** (`next.config.ts`): `Content-Security-Policy: frame-ancestors 'none'; base-uri 'self'; form-action 'self'; object-src 'none'`, `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: same-origin`, a `Permissions-Policy` that disables camera, microphone, geolocation and payment, and no `X-Powered-By`. The Docker image uses Next's `standalone` output.
- Proper user accounts (OIDC) are future work.

---

## 14. Failure handling

### 14.1 What happens when Redis has a problem

![Failure handling when Redis has a problem](diagrams/failure-handling.png)

**Local fallback limiter:** a Caffeine-backed, in-memory token bucket per identity on each node, whatever the rule's algorithm. It uses `limit ÷ throttlekit.fallback.node-count` (capacity and refill rate, at least 1), so a fleet of 3 nodes still roughly respects the limit while Redis is away. Fail-open therefore means "limited less precisely", not "not limited at all". It measures time with a monotonic clock, and its buckets are dropped when the circuit closes again, so the next outage starts fresh.

**While disconnected, Lettuce rejects commands instead of queueing them** (`DisconnectedBehavior.REJECT_COMMANDS`). Queueing would make every check wait out the timeout during an outage, then replay a flood of stale checks on reconnect. Lettuce still reconnects and re-subscribes pub/sub in the background.

**The service starts even when Redis is down.** Scripts load on first use, and the pub/sub subscription is started after startup and retried with backoff (0.5 s → 30 s).

![The Redis circuit breaker](diagrams/circuit-breaker.png)

**Measured**

- *Chaos test* (`RedisChaosTest`, Redis really stopped and restarted behind Toxiproxy): `FAIL_OPEN` keeps answering from the fallback (4 of 5 allowed at limit 4), `FAIL_CLOSED` blocks with `retryAfterMs = 1000`, the circuit opens and shows in `/actuator/prometheus`, and recovery is automatic. With 300 ms of injected latency, every check still answers in under 250 ms (50 ms script timeout, then the failure policy).
- *Under load* ([benchmarks.md §6](notes/benchmarks.md#6-when-redis-stalls-or-dies)): a **1 s Redis stall at 5,000 checks/s** degraded 3.3% of decisions and left the circuit closed; a **10 s outage** opened it after 3.6 s, every check was still answered, and it closed again ~4 s after Redis returned.

### 14.2 Resilience4j settings

| Setting | Value | Why |
|---|---|---|
| Script timeout (`EVAL`/`EVALSHA`) | **50 ms** (`throttlekit.redis.script-timeout`) | Way above normal (~1 ms), way below user-noticeable |
| Other Redis commands | **1 s** (`spring.data.redis.timeout`); connect timeout 500 ms | Connection handshake, pub/sub, `SCRIPT LOAD`, `PUBLISH`. A 50 ms handshake timeout couldn't connect over a slightly slow network |
| Circuit breaker window | last **5 s** (time-based), evaluated from **100** calls | Means the same at 500 and 15,000 checks/s. The first version used "last 100 calls": at 5k checks/s that is 20 ms, so a 1 s stall opened the circuit ([design.md](notes/design.md#the-circuit-breaker-judges-redis-not-the-node)) |
| Failure-rate threshold | **50 %** of calls failed (timeout or error) | No slow-call rule (`slow-call-rate-threshold: 100`): the 50 ms timeout already turns a slow Redis into failures, and calls that were slow *without* timing out were waiting in the JVM (cold start), not on Redis ([design.md](notes/design.md#the-circuit-breaker-judges-redis-not-the-node)) |
| Open-state wait | **5 s**, then half-open automatically | Stop hammering a sick Redis; recover without waiting for traffic |
| Half-open probes | **10** calls | A small probe avoids a thundering herd on recovery |
| Ignored exceptions | `IllegalArgumentException` | A programming error is not a Redis failure |
| Bulkhead (semaphore) | **500** concurrent Redis calls, `max-wait-duration: 0` (no queueing), **outside** the breaker | Caps pile-up; the excess gets the failure policy. A full bulkhead is node overload, so it is **not** recorded as a Redis failure: when it was, a 2× overload spike opened the circuit and degraded ~100% of checks ([design.md](notes/design.md#the-circuit-breaker-judges-redis-not-the-node)) |
| Event pipeline pool | Lettuce pool `max-active 4`, `max-idle 4`, `min-idle 1` | Only the decision-event pipelines borrow from it; checks share one multiplexed connection (a pool for checks measured worse: [benchmarks.md §8](notes/benchmarks.md#8-redis-connections-shared-or-pooled)) |
| Tomcat accept queue | `server.tomcat.accept-count: 1000` | The default 100 refused connections under a load test |
| Health indicator | reports the circuit, **never DOWN** | An open circuit means degraded, not down: failing health would get healthy pods restarted during a Redis outage |

### 14.3 Start-up: a node is ready only when it is warm

![What a limiter node does before it takes traffic](diagrams/startup-readiness.png)

A cold JVM is slow for its first requests (class loading, JIT, a new connection, a first Postgres lookup for the key). With the SDK's 50 ms timeout, the first checks after every deploy used to **fail open**. Two warm-ups run before the readiness probe flips to UP:

1. **`RedisWarmUp`**, at lifecycle phase 0 (before the web server): 2,000 real script calls, 16 in parallel, capped at 5 s (`throttlekit.redis.warm-up-calls`, `0` turns it off). It runs outside the circuit breaker, so a slow start can't be recorded as Redis failures.
2. **`StartupWarmUp`**, an `ApplicationRunner` that runs after the web server starts and before Spring Boot reports readiness (`throttlekit.warm-up.http-requests`, default 300, `0` turns it off): it preloads every rule, registers a **throwaway key that exists only in this process's memory**, sends real HTTP requests to its own port for a rule name that doesn't exist (a `404` that exercises Tomcat, the filters, key lookup, JSON parsing, validation and the controller without touching any counter, metric or event), serialises a sample response, and runs the real decision path on four throwaway in-memory rules (no events, and the meters are removed again).

Result: the first authenticated check after readiness went from **190–240 ms to a median of 20 ms** (max 26 ms over 10 starts). A load balancer that checks `/actuator/health/readiness` never sends a cold node traffic. Both warm-ups are best effort: if Redis is down at start, the service starts anyway.

### 14.4 Failure catalogue

| Failure | Impact | Mitigation |
|---|---|---|
| Redis down | No decisions from Redis | Per-rule fail-open/closed, circuit breaker, local fallback; recovers by itself |
| Redis slow | Latency inflation | 50 ms timeout (a timeout counts as a failure), bulkhead, circuit breaker |
| Postgres down | Can't edit rules or keys | Data plane keeps serving from cached rules and keys; admin API returns 503 |
| Clock skew between nodes | Wrong refill maths | All scripts use Redis `TIME`, never the app clock |
| Redis clock steps backwards | Over-admission | Scripts keep time monotonic per key |
| Hot key (one identity, huge traffic) | One Redis shard overloaded | Future: SDK local token reservation; key splitting |
| Memory growth | Redis OOM | TTL on every key, identity length cap, `volatile-ttl` eviction |
| Missed pub/sub message | Stale rule on one node | Version check, plus every node refreshes each cached rule in the background every 60 s |
| Rule update storm | Cache churn | Versioned rules; reload only when the version increases |
| Redis restart flushes scripts | `NOSCRIPT` errors | Catch, `SCRIPT LOAD`, retry once |
| Decision queue full | Analytics lose events | Drop and count (`events_dropped_total`). **Never block a decision for analytics** |
| Aggregator down | Dashboard goes blank | Decisions unaffected; the stream buffers up to `MAXLEN` and the aggregator resumes where it stopped |
| Node overloaded (a spike) | Latency | The bulkhead sheds the excess to the failure policy; the circuit stays closed |
| Cold node | Slow first checks | Warm-up before readiness (§14.3) |
| ThrottleKit unreachable from an app | The app can't check | SDK `onError` policy (§12.1) |

---

## 15. Security

![Who holds which secret](diagrams/security-boundaries.png)

| Area | Approach |
|---|---|
| Service keys | `tk_live_` + 43 random base62 characters (~256 bits). Stored as **SHA-256** (fine for high-entropy random keys and fast enough for the hot path; bcrypt would add ~50 ms per check). Validated keys are cached for 60 s, and a revocation is announced on `keys.revoked`, so it applies on every node at once. `last_used_at` is written at most once a minute per key, off the request thread. |
| Revocation timing | The eviction and the `keys.revoked` message happen **after the database commit** (`KeyRevocationBroadcaster`). Doing it inside the transaction let a request arriving before the commit reload the key as still valid and cache it for up to 60 s. |
| Key display | The full key is shown **once** at creation. After that, only `key_prefix` is shown. |
| Scopes | `CHECK` can only call `POST /v1/check`. `ADMIN` (a superset) can call everything under `/v1/`. `ADMIN` keys are only held by the dashboard server (and the operator who created them). |
| Input validation | Identity charset and length, `ruleId` pattern, cost range (and `cost` ≤ the rule's limit: `cost_exceeds_limit`), rule field `CHECK` constraints and limits (§11.2). Unknown JSON fields are rejected. Request bodies over **64 KiB** get `413` before they are read (a 20 MB body used to be parsed in full first). |
| Dashboard | Admin key stays server-side. HttpOnly, `SameSite=Strict`, HMAC-signed 12-hour session cookie. Login guesses are limited to **5 failures per client and 30 in total per 15 minutes**, counting guesses still being checked (in-process: one instance). Security headers: `frame-ancestors 'none'` / `X-Frame-Options: DENY`, `nosniff`, `Referrer-Policy`, `Permissions-Policy`; no `X-Powered-By`. With no password set there is no authentication: local development only. |
| Aggregator | With `AGGREGATOR_TOKEN` set, `/stats/*` and `/stream` need `Authorization: Bearer <token>` (the dashboard's proxy sends it; compared in constant time). `/health` and `/metrics` (counters and lag) stay open for probes and Prometheus. Without a token the port must be kept internal. |
| Limiter management port | With `TK_MANAGEMENT_TOKEN` set, every actuator endpoint **except `/actuator/health/**`** (`prometheus`, `metrics`, `circuitbreakers`, `info`) needs `Authorization: Bearer <token>` (Prometheus sends it with `authorization.credentials`); health stays open for liveness and readiness probes. The filter exists only in the management context, so it never touches the decision API. Without a token the port is open: keep it on an internal network. |
| Audit | Every rule change is written to `rule_audit` with actor (the key's name) and diff. |
| Transport | Plain HTTP for local dev; TLS terminated at a proxy or ingress in any shared environment. |
| Redis/Postgres | Not exposed outside the Docker network. In the bundled Compose files every port is published on `127.0.0.1` only, because Redis has no password there and the dev keys are public. Production: a Redis password/TLS through `REDIS_URL` (not exercised by the tests) and a real Postgres password (`DB_PASSWORD`). |
| Identities in analytics | The aggregator's "top throttled" shows identities as sent. If they are personal data (emails, IPs), send them hashed (the SDKs do for unusual values). |

![Revoking a key takes effect on every node at once](diagrams/key-revocation.png)

**Threats considered**

| Threat | Defence |
|---|---|
| A leaked CHECK key | It can only ask "may this pass?"; revoke it and it dies on every node immediately |
| A leaked ADMIN key | Revoke it. It is held only by the dashboard server and operators |
| Guessing the dashboard password | Attempt limit (per client and global), 500 ms delay per wrong guess, constant-time comparison |
| A crafted identity (`{`, `}`, huge strings) | Rejected by the validator, so it can't inject into the Redis hash tag or blow up key size |
| A flood of made-up rule names | Answered from an in-memory set of existing names: no database query per name |
| A huge request body | 64 KiB limit |
| Clickjacking the dashboard | `frame-ancestors 'none'` |
| Scraping internal metrics | Bearer token on the management port and the aggregator, and ports bound to localhost |
| Clock faults in Redis | Monotonic time per key |

**Not covered (known)**: SSO/RBAC beyond the two scopes, per-person audit identities, a distributed login throttle, NetworkPolicies/manifests, a Redis password in the dev stack. See [HANDOVER.md §11](HANDOVER.md#11-known-limitations).

---

## 16. Observability

![From a decision to the live dashboard](diagrams/decision-events.png)

### 16.1 Metrics (Prometheus, via Micrometer)

Scraped from the limiter at `:8081/actuator/prometheus` (needs the bearer token if `TK_MANAGEMENT_TOKEN` is set) and from the aggregator at `:8090/metrics`. All limiter metrics carry the common tag `application="limiter-service"`.

| Metric | Type | Labels |
|---|---|---|
| `throttlekit_decisions_total` | counter | `rule`, `outcome` (`allowed`/`blocked`), `degraded` |
| `throttlekit_decision_seconds` | histogram | `rule`, `algorithm` (includes Redis or the fallback) |
| `throttlekit_redis_seconds` | histogram | `script` (`fixed_window.lua`, …) |
| `throttlekit_redis_errors_total` | counter | `reason` (`timeout`/`error`/`circuit_open`/`bulkhead_full`) |
| `throttlekit_fallback_decisions_total` | counter | `rule`, `mode` |
| `throttlekit_rule_cache_reloads_total` | counter | `reason` (`load` = miss or periodic refresh, `pubsub` = change message, `names` = reload of the set of rule names) |
| `cache_gets_total`, `cache_puts_total`, `cache_evictions_total`, `cache_size`, `cache_load_*` | (Caffeine) | `cache="rules"` |
| `throttlekit_decision_events_dropped_total` | counter | queue full, or a batch that failed to write |
| `throttlekit_decision_events_written_total`, `…_failed_total`, `throttlekit_decision_events_queued` | counter / counter / gauge | events written, lost to a failed batch, waiting in the queue |
| `resilience4j_circuitbreaker_state` | gauge | `name="redis"`, `state` (`closed`/`open`/`half_open`/…); 1 for the current state |
| `resilience4j_circuitbreaker_calls_seconds_*`, `…_not_permitted_calls_total`, `…_failure_rate` | (Resilience4j) | `name`, `kind` |
| `jvm_*`, `http_server_requests_*`, `hikaricp_*`, `tomcat_*` | (Spring/JVM) | standard |
| `throttlekit_aggregator_events_total`, `…_errors_total` | counter | (aggregator, no labels) |
| `throttlekit_aggregator_connected` | gauge | (aggregator) 1 if the last stream read succeeded |
| `throttlekit_aggregator_lag_entries` | gauge | (aggregator) entries not yet delivered to the consumer group, from `XINFO GROUPS` (`NaN` if unknown) |

> Keep the label cardinality low. **Never** put `identity` in a Prometheus label, because millions of identities would mean millions of time series. Per-identity data lives only in the aggregator.

Suggested alert expressions: [HANDOVER.md §7.1](HANDOVER.md#71-what-to-monitor).

### 16.2 Prometheus and Grafana (provisioned from `deploy/`)

Two Prometheus configurations, chosen by which Compose file you use. Job names (`limiter-service`, `aggregator`) are the same in both because the Grafana dashboards select on them:

| File | Used when | Targets |
|---|---|---|
| `deploy/prometheus/prometheus.yml` | `pnpm infra:up` (apps run on your machine) | `host.docker.internal:8081`, `host.docker.internal:8090` (no credentials: don't set `TK_MANAGEMENT_TOKEN` on a host-run limiter) |
| `deploy/prometheus/prometheus.stack.yml` | `pnpm stack:up` (apps in Docker) | `limiter:8081` with `authorization.credentials` = `TK_MANAGEMENT_TOKEN`, `aggregator:8090` |

Two dashboards (`deploy/grafana/dashboards/`), provisioned automatically:

1. **ThrottleKit - Service health** (`throttlekit-health`): decisions/s by outcome, decision latency p50/p99, "Redis circuit closed?", Redis errors/s by reason, failure-policy decisions/s, degraded decisions (5 m), Redis script latency p99, events written vs dropped, aggregator lag, JVM heap.
2. **ThrottleKit - Rules** (`throttlekit-rules`): allowed/s, blocked/s, block ratio and decision p99, per rule.

![Grafana: service health](screenshots/grafana-service-health.png)

![Grafana: rules](screenshots/grafana-rules.png)

Redis' own memory and commands are not dashboarded (add `redis_exporter` if wanted).

### 16.3 Logs

Standard Spring log lines on stdout (the default text pattern; not JSON). Individual decisions are **not** logged; that is the stream's job. Rule changes are recorded in the audit table, not the log. What *is* logged:

- circuit state transitions, with the failure rate and call counts behind them, and "Redis circuit closed again";
- script preload and `NOSCRIPT` reloads;
- start-up warm-up summaries; the creation of the bootstrap admin key (its prefix only);
- failures writing decision events (at most one line per 10 s), pub/sub problems.

`requestId` is in the logging MDC and in every response header and error body; the default pattern doesn't print it.

---

## 17. Configuration reference

Every setting has a development default (`.env.example` lists the environment variables). The ones to change for production are collected in [HANDOVER.md §5.3](HANDOVER.md#53-production-configuration-change-all-of-these).

### 17.1 Limiter service (`application.yml` / env)

| Property | Env | Default |
|---|---|---|
| `server.port` | `PORT` | `8080` |
| `server.shutdown` | | `graceful` |
| `server.tomcat.accept-count` | | `1000` (the default 100 refused connections under load) |
| `management.server.port` | `MANAGEMENT_PORT` | `8081` |
| `management.endpoints.web.exposure.include` | | `health,info,prometheus,metrics,circuitbreakers` |
| `spring.threads.virtual.enabled` | | `true` |
| `spring.datasource.url` | `DB_URL` | `jdbc:postgresql://localhost:5432/throttlekit` |
| `spring.datasource.username` / `password` | `DB_USER` / `DB_PASSWORD` | `throttlekit` / `throttlekit` |
| `spring.data.redis.url` | `REDIS_URL` | `redis://localhost:6379` (password and TLS go in the URL) |
| `spring.data.redis.timeout` | | `1s` (everything except the rate-limit scripts) |
| `spring.data.redis.connect-timeout` | | `500ms` |
| `spring.data.redis.lettuce.pool.*` | | `enabled: true`, `max-active: 4`, `max-idle: 4`, `min-idle: 1` (decision-event pipelines only) |
| `spring.jackson.deserialization.fail-on-unknown-properties` | | `true` |
| `throttlekit.redis.script-timeout` | | `50ms` (hot path: `EVAL`/`EVALSHA`) |
| `throttlekit.redis.warm-up-calls` | | `2000` (script calls before the web server starts; `0` turns it off) |
| `throttlekit.redis.share-connection` | | `true` (one multiplexed connection for the hot path; `false` borrows pooled connections per command, measured worse) |
| `throttlekit.warm-up.http-requests` | | `300` (requests the node sends to itself before reporting ready; `0` turns it off) |
| `throttlekit.http.max-body-size` | | `64KB` (larger request bodies get `413`) |
| `throttlekit.rules.cache-ttl` | | `60s` (background refresh of a cached rule) |
| `throttlekit.rules.idle-eviction` | | `1h` (a rule nobody checked for an hour is dropped from the cache) |
| `throttlekit.auth.cache-ttl` | | `60s` (cached service-key lookups) |
| `throttlekit.fallback.node-count` | `TK_NODE_COUNT` | `1` (the failure-policy fallback divides each limit by this) |
| `throttlekit.events.queue-size` | | `10000` |
| `throttlekit.events.stream-maxlen` | | `1000000` (`XADD MAXLEN ~`) |
| `throttlekit.events.stream-key` | | `decisions` |
| `throttlekit.events.batch-size` | | `500` |
| `throttlekit.events.node-id` | `TK_NODE_ID` | empty → `HOSTNAME`, else `COMPUTERNAME`, else a random id |
| `throttlekit.bootstrap-admin-key` | `TK_BOOTSTRAP_ADMIN_KEY` | empty. If set (at least 16 characters; shorter is ignored with a warning) and no keys exist yet, an ADMIN key is created on start |
| `throttlekit.management.token` | `TK_MANAGEMENT_TOKEN` | empty: open. If set, actuator endpoints except health need it as a bearer token |
| `resilience4j.circuitbreaker.instances.redis.*`, `resilience4j.bulkhead.instances.redis.*` | | the values of §14.2 |
| `logging.level.dev.throttlekit` | | `INFO` |

### 17.2 Aggregator (environment)

| Env | Default |
|---|---|
| `AGGREGATOR_PORT` (falls back to `PORT`) | `8090` |
| `REDIS_URL` | `redis://localhost:6379` |
| `STREAM_KEY` / `CONSUMER_GROUP` | `decisions` / `aggregator` |
| `CONSUMER_NAME` | `$HOSTNAME`, else `aggregator-1` (keep it stable: a restarted aggregator re-reads its own pending entries) |
| `RETENTION_MINUTES` | `15` |
| `AGGREGATOR_TOKEN` | empty: open. If set, `/stats/*` and `/stream` need it as a bearer token |

### 17.3 Dashboard (environment)

| Env | Default | Purpose |
|---|---|---|
| `LIMITER_URL` | `http://localhost:8080` | The limiter's API |
| `LIMITER_MANAGEMENT_URL` | `http://localhost:8081` | Actuator health (a separate port) |
| `AGGREGATOR_URL` | `http://localhost:8090` | Stats and the live stream |
| `AGGREGATOR_TOKEN` | empty | Bearer token sent to the aggregator (same value as the aggregator's) |
| `GRAFANA_URL` | `http://localhost:3001` | The link on the Settings page |
| `TK_ADMIN_KEY` | empty | ADMIN-scope service key (server-side only) |
| `DASHBOARD_PASSWORD` | empty | The login password. **Empty means no login at all** (local development only) |
| `SESSION_SECRET` | empty | Cookie signing; at least 16 characters, required when a password is set |
| `SESSION_COOKIE_SECURE` | `false` | `true` behind HTTPS |

### 17.4 SDK and example settings

The Node SDK and the Spring starter are configured in the calling application (§12). The example apps read `THROTTLEKIT_URL`, `THROTTLEKIT_KEY`, `THROTTLEKIT_RULE` (and `EXPRESS_DEMO_PORT`, default 3002; the Spring demo listens on 8082).

---

## 18. Local development

### 18.1 Prerequisites

- **JDK 21** (Temurin). The build refuses older JDKs. Set `JAVA_HOME` to it (and point VS Code's Java extension at it: see the root README)
- Node.js 22 + pnpm 11 (`corepack enable`)
- Maven is optional: the repo ships the Maven wrapper (`mvnw` / `mvnw.cmd`)
- Docker Desktop
- k6 (for load tests)

### 18.2 First run

**Everything in Docker** (the quickest way to see it):

```bash
git clone <repo> throttlekit && cd throttlekit
pnpm install
pnpm stack:up                  # builds and starts Redis, Postgres, limiter, aggregator, dashboard, Prometheus, Grafana
deploy/demo/seed.sh            # 5 demo rules + 3 keys (writes a CHECK key to deploy/demo/.check-key)
# open http://localhost:3000   (password: admin)
```

**Develop with hot reload** (infrastructure in Docker, apps on your machine):

```bash
cp .env.example .env
pnpm infra:up                  # Redis, Postgres, Prometheus, Grafana, Toxiproxy
TK_BOOTSTRAP_ADMIN_KEY=tk_dev_admin_change_me ./mvnw -pl apps/limiter-service spring-boot:run     # Windows: mvnw.cmd
# or, with throwaway containers instead of docker compose:
# ./mvnw -pl apps/limiter-service spring-boot:test-run
pnpm --filter @throttlekit/aggregator dev
pnpm --filter @throttlekit/dashboard dev
# open http://localhost:3000
```

The limiter only creates an ADMIN key on first start if `TK_BOOTSTRAP_ADMIN_KEY` is set (the Docker stack sets it). For the demo data: `deploy/demo/seed.sh`, then `k6 run -e API_KEY=$(cat deploy/demo/.check-key) deploy/k6/demo-full.js` to fill the live view.

### 18.3 The Compose files (`deploy/`)

![What runs where](diagrams/deployment.png)

**`docker-compose.yml` (infrastructure; project name `throttlekit`):** every port is published on `127.0.0.1` only.

| Service | Image | Notes |
|---|---|---|
| `redis` | `redis:7-alpine` | `--maxmemory 512mb --maxmemory-policy volatile-ttl --appendonly no`; port 6379; health check `redis-cli ping` |
| `postgres` | `postgres:16-alpine` | database/user/password `throttlekit`; named volume `pgdata`; port 5432; health check `pg_isready` |
| `toxiproxy` | `ghcr.io/shopify/toxiproxy:2.12.0` | `deploy/toxiproxy/toxiproxy.json` defines proxy `redis` on `:26379` → `redis:6379`; API on `:8474`. Point the limiter's `REDIS_URL` at `26379` to inject faults |
| `prometheus` | `prom/prometheus:v3.5.0` | mounts `prometheus.yml`; port 9090 |
| `grafana` | `grafana/grafana:12.1.0` | dashboards and datasource provisioned from `deploy/grafana/`; anonymous **Viewer** access on; port 3001 |

**`docker-compose.apps.yml` (applications; always used *together with* the file above):**

| Service | Built from | Notable settings |
|---|---|---|
| `limiter` | `apps/limiter-service/Dockerfile` | ports 8080/8081; `TK_BOOTSTRAP_ADMIN_KEY`, `TK_MANAGEMENT_TOKEN` (dev values) |
| `aggregator` | `apps/aggregator/Dockerfile` | port 8090; `CONSUMER_NAME`, `AGGREGATOR_TOKEN` (dev value) |
| `dashboard` | `apps/dashboard/Dockerfile` | port 3000; `DASHBOARD_PASSWORD=admin`, the other dashboard variables |

It also makes Prometheus use `prometheus.stack.yml` (scraping `limiter:8081` with the token). `pnpm stack:up` = both files with `up -d --build`; `pnpm stack:down` = `down -v` (**wipes the Postgres volume**).

All secrets in these files are **development defaults**; see [HANDOVER.md §5.3](HANDOVER.md#53-production-configuration-change-all-of-these).

### 18.4 Common commands

| Task | Command |
|---|---|
| Build everything | `pnpm build` |
| Test everything | `pnpm test` |
| Lint / typecheck | `pnpm lint` / `pnpm typecheck` |
| Run all dev servers | `pnpm dev` |
| Java only | `./mvnw verify` |
| One Java module | `./mvnw -pl apps/limiter-service -am verify` |
| One TS package | `pnpm --filter @yourscope/throttlekit-node test` |
| Regenerate API types | `pnpm contracts:gen` |
| Re-render doc diagrams | `pnpm docs:diagrams` |
| Infra up / logs / down (wipes volumes) | `pnpm infra:up` / `pnpm infra:logs` / `pnpm infra:down` |
| Full stack | `pnpm stack:up` / `pnpm stack:down` |
| Seed demo data | `deploy/demo/seed.sh` |
| Load tests | `k6 run deploy/k6/steady.js` (also `spike`, `soak`, `boundary-burst`, `hot-key`, `sdk-express`, `demo-full`, `demo-mixed`) |
| Memory per million keys | `N=1000000 deploy/bench/memory-per-key.sh` |
| Version / publish the Node SDK | `pnpm changeset` / `pnpm release` |

---

## 19. Testing strategy

![Testing pyramid](diagrams/testing-pyramid.png)

**Current totals** (surefire / Vitest): **limiter-service 150**, spring-boot-starter 23, sdk-node 28, aggregator 22, dashboard 8. Java tests that need Redis or Postgres use **real containers** (Testcontainers); nothing mocks the thing being tested.

### 19.1 Must-have tests

| Test | Asserts | Class |
|---|---|---|
| **Race proof (Phase 1)** | Naive `GET`+`INCR`: 1,000 parallel requests at limit 100 → **more than 100** allowed | `NaiveLimiterRaceTest` |
| **Race fixed (Phase 2)** | The same test against each Lua algorithm → **exactly 100** allowed | `AtomicAlgorithmsRaceTest` |
| **Property: bound** (jqwik, 250 timelines × 4 algorithms) | For any random timeline, allowed count in any window ≤ the theoretical bound (§19.2); blocked ⇒ `retryAfterMs > 0`; allowed ⇒ `0`; waiting exactly `retryAfterMs` succeeds; **including timelines where the clock steps backwards** | `AlgorithmBoundsPropertiesTest` |
| **Clock going backwards** | Each algorithm's reproduction of the over-admission found in Phase 8 | `ClockGoingBackwardsTest` |
| **Time travel** | Passing `now` explicitly gives deterministic results at window edges | the four `…AlgorithmTest` classes |
| **Boundary burst** | Fixed window allows ~2× at the edge; sliding window does not | `FixedWindowAlgorithmTest`, `SlidingWindowAlgorithmTest` |
| **retryAfter when a window is full** | The real wait, not a lower bound | `SlidingWindowRetryAfterTest` |
| **Cost larger than the limit** | `400 cost_exceeds_limit` for all four algorithms, with burst and overrides | `CostExceedsLimitTest` |
| **Redis keys** | Format with UUID; unsafe identities rejected | `RedisKeysTest`, `RuleRecreateTest` (a re-created rule starts fresh) |
| **Propagation** | Two limiter instances; update a rule on one; the other uses the new limit within 1 s | `RulePropagationTest` |
| **Missed pub/sub** | The periodic refresh heals a missed message; a rule re-created under the same name is never served from the old copy; 10,000 unknown rule names cost one query | `RuleCacheTest` |
| **Key revocation timing** | A request between revoke and commit can't leave the key cached as valid | `KeyRevocationTimingTest` |
| **Chaos: Redis stop** | FAIL_OPEN → fallback decisions (`degraded=true`); FAIL_CLOSED → blocked; on restart → normal | `RedisChaosTest` |
| **Toxiproxy latency** | 300 ms latency → every check still answers in time → circuit shows in metrics | `RedisChaosTest` |
| **Breaker design** | A full bulkhead never opens the circuit; timeouts and errors do | `RedisGuardTest` |
| **NOSCRIPT** | `SCRIPT FLUSH` mid-test; the next call still succeeds | `LuaScriptExecutorTest` |
| **Failure policy** | FAIL_OPEN / FAIL_CLOSED answers while Redis is unavailable | `FailurePolicyTest`, `LocalFallbackLimiterTest` |
| **Decision events** | Batching, drop on overflow, never blocks | `DecisionEventPublisherTest`, `SimulateAndEventsApiTest` |
| **Simulator** | Doc example (20 allowed, first block #21), boundary attack, validation | `SimulatorOffsetsTest`, `SimulateAndEventsApiTest` |
| **Input limits** | 64 KiB body limit (declared and chunked) | `RequestSizeLimitTest` |
| **Management token** | Actuator needs the token; health doesn't; the main port is unaffected | `ManagementTokenTest` |
| **Warm-up** | Real HTTP warm-up before readiness, throwaway key gone, no meters or events left | `StartupWarmUpTest`, `DecisionWarmUpTest`, `RedisWarmUpTest` |
| **Audit index** | The audit filter uses the V2 index | `AuditIndexTest` |
| **API** | Check, rules (ETag/If-Match), keys, scopes, errors | `CheckApiTest`, `RuleApiTest`, `KeyApiTest`, `IfMatchTest` |
| **SDK** (Vitest, 28) | Headers set, 429 body, timeout → `onError`, 503 on fail-closed, identity hashing | `packages/sdk-node/test` |
| **Starter** (23) | SpEL key resolution; 429/503 mapping before an app's `@ControllerAdvice`; fail-closed; auto-configuration | `packages/spring-boot-starter/src/test` |
| **Aggregator** (22) | Rollups, latency histogram, top-K, HTTP + token, real-Redis consumer (resume, `NOGROUP` recovery) | `apps/aggregator/test` |
| **Dashboard** (8) | Login attempt limiter: per-client, global, parallel guesses, window expiry | `apps/dashboard/test` |

Not covered by an automated test: the running API against `openapi.yaml` (drift is prevented by generating the TypeScript types from the spec, committed and checked by the CI `contracts` job once CI is enabled); Redis Cluster; a Redis password/TLS connection.

### 19.2 Theoretical bounds (for property tests)

| Algorithm | Max allowed in any period of length `W` |
|---|---|
| Fixed window | `2 × limit` (across a boundary) |
| Sliding window counter | `limit` within each fixed window, and `2 × limit` in any span of window length. The weighted estimate assumes the previous window was evenly spread. If its traffic was bunched at its end, a span can hold up to 2×. Random timelines stay close to `limit`. |
| Token bucket | `capacity + rate × W` |
| Leaky bucket | `capacity + rate × W` |

With backwards clock steps, the bounds are checked against the **latest time seen** (the time a key is allowed to believe), which is exactly what the scripts guarantee.

---

## 20. Build roadmap

Each phase ends with a **"Done when"** check. Don't move on until it passes.

> The test counts in the **Result** lines below are the totals *at the end of that phase*. The current totals are in §19.

### Phase 0 — Monorepo skeleton (days 1–2)

- [x] `git init`; add `.gitignore`, `.editorconfig`, `.nvmrc`, `.java-version`
- [x] Root `package.json`, `pnpm-workspace.yaml`, `turbo.json`
- [x] Maven wrapper, root `pom.xml` (parent + modules), `scripts/mvn.mjs`
- [x] Empty `apps/limiter-service` (Spring Boot parent; Web, Actuator, JDBC, Flyway, Postgres, Data Redis, Validation)
- [x] Empty `apps/aggregator`, `apps/dashboard` (`create-next-app`), `packages/sdk-node`, `packages/contracts`, `packages/spring-boot-starter`
- [x] `deploy/docker-compose.yml`
- [x] GitHub Actions CI with `java`, `node`, `contracts` and `docker` jobs, **written** in `docs/ci/ci.yml` *(not yet enabled: it has to be moved to `.github/workflows/`, which needs a token with the `workflow` scope)*

**Done when:** `pnpm infra:up` starts the infrastructure, `pnpm build` builds every module and CI is green *(CI: written; running it needs the step above)*.

### Phase 1 — The naive limiter, wrong on purpose (days 3–4)

- [x] `NaiveLimiter`: `GET` → compare → `INCR` with `EXPIRE` → `NaiveFixedWindowLimiter` in `apps/limiter-service/.../limiter/naive/`
- [x] Concurrency test: 1,000 virtual threads, limit 100 → `NaiveLimiterRaceTest` (plus a deterministic two-thread interleaving test)

**Done when:** you have a test that **proves** it over-admits. Keep it in the repo as `NaiveLimiterRaceTest`, because it justifies everything after it.

**Result:** ✅ 1,000 concurrent requests at limit 100 admitted **490, 510, 636 and 549** across four runs, about 5–6× the limit. See [design.md](notes/design.md#atomicity-check-then-act-vs-one-atomic-script).

### Phase 2 — Atomic algorithms in Lua (weeks 1–2)

- [x] `LuaScriptExecutor` (load at startup, `EVALSHA`, reload on `NOSCRIPT`)
- [x] `fixed_window.lua` → `sliding_window.lua` → `token_bucket.lua` → `leaky_bucket.lua`
- [x] `RateLimitAlgorithm` interface + 4 implementations
- [x] Testcontainers tests per algorithm with injected `now`
- [x] jqwik property tests (§19.2)
- [x] Race test now admits exactly 100 for every algorithm

**Done when:** all four algorithms pass unit, integration and property tests.

**Result:** ✅ The same 1,000-request burst admits **exactly 100** for all four algorithms (naive limiter: 490–1,000). 50 tests in `limiter-service`, including 4 jqwik properties at 250 random timelines each. The property tests caught a real bug, where a caller waiting exactly `retryAfterMs` could still be blocked by float noise. See [design.md](notes/design.md).

### Phase 3 — Decision API and rule management (week 2)

- [x] Flyway `V1__init.sql` (§10.1)
- [x] Write `packages/contracts/openapi.yaml` for `/v1/check` and `/v1/rules`
- [x] `POST /v1/check` with validation and error shapes
- [x] Rule CRUD + overrides + audit + `If-Match` versioning
- [x] Caffeine rule cache + `rules.updated` publish/subscribe + 60 s background refresh
- [x] Override resolution (identity → tier → default)
- [x] Service keys: table, `POST /v1/keys`, auth filter, scopes, bootstrap admin key

**Done when:** changing a rule via the API changes behaviour on **two running instances within 1 second**.

**Result:** ✅ `RulePropagationTest` runs two separate app instances on one Postgres and Redis. Changes made on node A reach node B in **38–62 ms** (updates, disable, delete, a create replacing a cached miss, and key revocation). 82 tests in `limiter-service`.

### Phase 4 — Failure policy and resilience (weeks 2–3)

- [x] Resilience4j timeout + circuit breaker + bulkhead around Redis (§14.2)
- [x] `failure_mode` handling + `degraded` flag
- [x] Local fallback limiter
- [x] Chaos test (stop the Redis container) and Toxiproxy latency test
- [x] Micrometer metrics (§16.1)

**Done when:** killing Redis gives exactly the configured behaviour, recovery is automatic and the circuit state shows up in metrics.

**Result:** ✅ `RedisChaosTest` stops and restarts a real Redis container behind Toxiproxy: `FAIL_OPEN` limits locally, `FAIL_CLOSED` blocks with a 1 s retry, the open circuit appears in `/actuator/prometheus` (health stays up), and recovery is automatic 1.1–3.3 s after Redis returns. 300 ms of injected latency is cut to under 250 ms per check. 99 tests in `limiter-service`.

### Phase 5 — Node SDK (week 3)

- [x] `ThrottleKitClient` (undici pool, timeout) using generated contract types
- [x] `throttle()` Express middleware (§12.2)
- [x] Vitest tests with a mock server
- [x] `tsup` dual build, `exports` map, README
- [x] `examples/express-demo`
- [x] Changesets; `npm pack` locally, then publish scoped with `--access public` *(packed and installed into a fresh app; publishing is your step: rename `@yourscope` first)*

**Done when:** a fresh Express app adds rate limiting with **one install and one middleware**.

**Result:** ✅ The packed tarball (13.5 KB; `dist/`, README, `package.json`; only dependency `undici`) was installed into a new npm project outside the monorepo. A 12-line Express app using `throttle()` ran against the **real** limiter: 5 requests allowed, then `429` with `Retry-After`; another caller unaffected. 28 Vitest tests (client + middleware against a mock server). Found along the way: the limiter's very first check after startup took over 50 ms, so that one request failed open (issue 017).

### Phase 6 — Spring Boot starter (week 3)

- [x] `@RateLimit`, `RateLimitAspect` with SpEL, `ThrottleKitProperties`
- [x] Auto-configuration + `AutoConfiguration.imports`
- [x] `@ControllerAdvice` → 429
- [x] `examples/spring-demo`
- [x] Publish to Maven Local, then GitHub Packages *(Maven Local done; GitHub Packages needs your token: steps in §12.3)*

**Done when:** a second Spring app is protected with **only a dependency and an annotation**.

**Result:** ✅ A new Spring Boot project outside the monorepo, with the starter from Maven Local as its only extra dependency and one `@RateLimit` on its controller, ran against the **real** limiter: 5 requests allowed, then `429` with `Retry-After`; another caller unaffected. 23 starter tests (MVC integration tests against a mock ThrottleKit, auto-configuration tests). Identity hashing is byte-for-byte the same as the Node SDK (checked with ASCII and Unicode input). Found along the way: a body-read timeout was mislabelled as an invalid response, and the first request after each app start timed out on a cold JVM. Both are fixed (classification fix, warm-up before the web server starts).

### Phase 7 — Metrics pipeline and dashboard (week 4)

- [x] Limiter: bounded in-memory queue → background batch `XADD` (pipelined) → drop on overflow
- [x] Aggregator: `XREADGROUP` consumer, `XACK`, per-second rollups, top-K per rule, 15-minute ring buffer
- [x] Aggregator HTTP: `/stats/*` + `/stream` SSE
- [x] Dashboard: Live, Rules (list/editor/simulator/audit), Keys, Settings
- [x] `POST /v1/rules/{name}/simulate` using real scripts with synthetic `now`
- [x] Grafana dashboards provisioned

**Done when:** the dashboard matches §13 and updates live while k6 is running.

**Result:** ✅ Full stack (limiter jar, aggregator, production dashboard build, Redis and Postgres) under a mixed k6 load (`deploy/k6/demo-mixed.js`): the Live view updated every second over SSE, showing ~1,500 allowed/s and up to ~550 throttled/s, with the three bots at the top of "top throttled". In the editor, the simulator showed the boundary attack letting 20 through on a fixed window and 10 on a sliding window. Tests: 113 in `limiter-service`, 17 in the aggregator (including real-Redis consumer tests).

### Phase 8 — Performance and hardening (weeks 4–5)

- [x] k6 scripts: `steady`, `spike`, `soak`, `boundary-burst`, plus `hot-key`, `sdk-express`, `demo-mixed`, `demo-full` (`deploy/k6/`); every run also checks the `degraded` field, so a fast answer from the failure policy can't pass for a healthy one
- [x] Profile with JFR: the JVM used ~14% CPU at 10,000 checks/s, ZGC paused 5.5 ms in total, and the top allocator is Tomcat's request bookkeeping, not ThrottleKit code, so there was **no hot-path allocation worth removing**. The profile led instead to the real problems (below)
- [ ] Experiment: SDK local token reservation (take 10 at once, spend locally) and measure the accuracy-vs-latency trade-off: `deploy/bench/reservation.mjs` is written, **not yet run**
- [x] Security review against §15: tokens on the aggregator and the management port, dashboard login throttle, 64 KiB body limit, `cost_exceeds_limit`, security headers, Compose ports on `127.0.0.1`, revocation after commit, and live checks that CHECK keys get 403 on every admin endpoint
- [x] Write `docs/notes/design.md`, `docs/notes/benchmarks.md`, `docs/ALGORITHMS.md`, `docs/DEMO.md`, `docs/HANDOVER.md` and the circuit breaker and Spring Boot 4 decisions
- [x] README with architecture diagram, annotated repository layout, quick start and screenshots (a demo GIF was not made; [DEMO.md](DEMO.md) is the demo script)

**What Phase 8 found and fixed** (each with a test or a measurement; see [design.md](notes/design.md) ):

| Found | Fix |
|---|---|
| The Redis clock stepping back over-admitted (15 requests in 700 ms at limit 5) | Per-key monotonic time in all four scripts |
| `retryAfterMs` of a full sliding window was a lower bound (a second 429) | The real wait, property-tested |
| `cost` above the limit was blocked forever with a finite retry-after | `400 cost_exceeds_limit` |
| A deleted and re-created rule inherited old counters | Redis keys use the rule's UUID |
| Key revocation was announced before the commit | `KeyRevocationBroadcaster`, after commit |
| 10,000 unknown rule names = 10,000 database queries | An in-memory set of rule names |
| The circuit breaker opened on a healthy Redis (a 1 s stall degraded 25,000 checks; a 2× overload degraded ~100%; a cold JVM opened it) | [design.md](notes/design.md#the-circuit-breaker-judges-redis-not-the-node): time-based window, no slow-call rule, bulkhead outside the breaker, warm-up |
| The first check after a start took 190–240 ms (over the SDK's 50 ms timeout) | `StartupWarmUp` before readiness: median 20 ms |
| The decision-event pipeline opened a Redis connection per batch (25,477 in 4 min) | A small Lettuce pool |
| Tomcat refused connections at the default backlog | `accept-count: 1000` |
| The dashboard login was prerendered at build time, so every Docker image looped between `/login` and `/` | `force-dynamic` |
| A 20 MB body was parsed in full before validation | 64 KiB limit |
| Spring Boot 3.5 was past its support window | Spring Boot 4.2 ([design.md](notes/design.md#spring-boot-42)), including the silent Flyway-starter trap |

**Done when:** you can state measured throughput, p50/p99 and memory per million keys, and defend them.

**Result:** ✅ on one laptop ([benchmarks.md](notes/benchmarks.md)): **~10,000 checks/s per node with p99 22–39 ms and no failures; ~12,500/s with 99.8% answered by Redis**; at overload the node sheds the excess to the failure policy (0.02% failed requests) instead of falling over; **171–179 MB of Redis memory per million keys** (232–240 MB with hashed identities); a 10 s Redis outage never left a check unanswered. Still to measure: sliding-window throughput, hot key, 3 nodes, end-to-end through the SDK, the reservation experiment, a soak run (`benchmarks.md` §12).

### Timeline at a glance

![Build roadmap Gantt chart](diagrams/roadmap.png)

---

## 21. Benchmarks

Full results, method and caveats: **[benchmarks.md](notes/benchmarks.md)**. Summary (single limiter node, one laptop running everything, Redis in Docker Desktop):

| Scenario | Throughput | p50 | p99 | Notes |
|---|---|---|---|---|
| Single node, token bucket, 50k identities | 4,998/s → 9,854/s → 12,252/s → 14,243/s (targets 5k → 15k) | 1.6 → 4.9 → 7.2 → 16.6 ms | 9.1 → 39 → 52 → 95 ms | 0 failed requests at every step; 0% / 0% / 0.2% / 5% answered by the failure policy |
| Single node, sliding window, 50k identities | not measured | | | `deploy/k6/steady.js` |
| Single node, 1 hot identity | not measured | | | `deploy/k6/hot-key.js` |
| 3 nodes, 1 Redis | not measured | | | |
| Through Express SDK | not measured | | | `deploy/k6/sdk-express.js` |
| SDK with local reservation | not measured | | | `deploy/bench/reservation.mjs`; accuracy loss to be measured |
| Overload (spike to 30k/s) | 8,817/s average | 29 ms | 218 ms | 0.02% failed; the excess shed to the failure policy; the circuit stayed closed |
| Redis stall / outage | | | 121 ms / 411 ms | 1 s stall: 3.3% degraded; 10 s outage: every check answered |
| First check after a start | | **20 ms** (median) | max 26 ms | was 190–240 ms |
| Redis memory per 1M keys (per algorithm) | n/a | n/a | n/a | **171–179 MB** short identities, 232–240 MB hashed |

**The demo** is now its own document: **[DEMO.md](DEMO.md)** (a 20-minute script covering the problem, live traffic, a live rule change, the boundary attack in the simulator, Redis going down and recovering, keys and audit, and integration), with `deploy/demo/seed.sh` and `deploy/k6/demo-full.js` to prepare it.

---

## 22. Design decisions

These are short decision records: what was decided and why. Several of them clarify points the original guide left open or inconsistent.

| # | Decision | Why |
|---|---|---|
| D1 | **Spring MVC + virtual threads + Lettuce sync API**, not WebFlux | Simple blocking code, near-reactive throughput on Java 21, far easier to debug and profile |
| D2 | **Every algorithm uses one Redis HASH key**; window identity is stored *inside* the hash | Scripts never build key names inside Lua (that is unsafe on Redis Cluster), and the time source stays in Redis |
| D3 | **Key format `rl:{<ruleUuid>:<identity>}:<algo>`** | Hash tag for cluster-readiness; algorithm suffix avoids reading the old state shape after an algorithm change. The rule's **UUID**, not its name, so a rule that is deleted and created again under the same name starts with fresh counters instead of inheriting throttled identities |
| D4 | **All scripts return `{allowed, remaining, retry_ms, reset_ms, now_ms}`** | One mapping path in Java. `now_ms` lets `resetAt` come from Redis' clock |
| D5 | **Optional `now` argument** in scripts, used only by the simulator and tests | Deterministic tests and a faithful simulator, while production always uses Redis `TIME` |
| D6 | **Rule `name` is the public, immutable `ruleId`** | Human-readable in code (`ruleId: "payments-strict"`); UUID stays internal |
| D7 | **`/v1/check` returns 200 for both allow and block** | Separates "you are limited" from "ThrottleKit failed"; the SDK maps block → 429 |
| D8 | **Stats and SSE live in the aggregator, not the limiter** | The aggregator owns that data, and the limiter stays focused on the hot path |
| D9 | **Overrides gain a `burst` column; check requests gain `attributes`** | Tier overrides need a way to know the caller's tier, and token-bucket overrides need a burst |
| D10 | **Service keys hashed with SHA-256 + cached** | Keys are random and high-entropy, so a slow hash adds latency without adding security |
| D11 | **Decision events are best-effort** | Analytics must never slow or block a decision |
| D12 | **pnpm + Turborepo for TS, Maven for Java** | Each ecosystem uses its native tool; Turborepo drives Maven through tiny `package.json` scripts |
| D13 | **OpenAPI spec in `packages/contracts` as the API source of truth** | The SDK, the dashboard and the service can't drift apart silently |
| D14 | **SDK does not retry `/v1/check`** | A retry doubles latency on the hot path for little benefit |
| D15 | **Spring Boot 4.2** (was 3.5 until Phase 8) | v1 started on 3.5 to match the original guide, but 3.5 is past its open-source support window and Boot 4 was released with a Resilience4j module (`resilience4j-spring-boot4`). Upgraded once everything else was green, as its own change: Jackson 3, modular starters, Testcontainers 2 (ADR 0004, supersedes ADR 0002) |
| D16 | **TypeScript 5.9 and ESLint 9** | Newest versions that every tool in the repo (openapi-typescript, typescript-eslint, eslint-config-next) supports today |
| D17 | **10⁻⁶ tolerance (`EPS`) in Lua admission checks** | Float refill maths must not block a request that exactly fits. Retrying after exactly `retryAfterMs` must succeed. The error allowed is microseconds of early admission |
| D18 | **Two Redis timeouts: 50 ms for scripts, 1 s for everything else** | One 50 ms timeout also applied to the connection handshake, so a slightly slow network could never connect. Found by the chaos test |
| D19 | **Lettuce rejects commands while disconnected** | Queued commands would make each check wait out the timeout, then replay stale checks on reconnect |
| D20 | **Pub/sub subscribes after startup, with retries** | A Spring-managed listener container fails startup when Redis is down, although the data plane works without Redis |
| D21 | **Node SDK requires Node.js 22.19+** | undici 8 needs it, and Node 20 is end-of-life (April 2026) |
| D22 | **Starter warms its client up before the web server starts** | The first call on a cold JVM took ~100 ms, over the 50 ms timeout, so every app restart let the first protected request through unlimited |
| D23 | **Per-key monotonic time in every Lua script** | A Redis clock that steps back (failover, NTP) made the fixed window admit 15 requests in 700 ms at limit 5 and the token bucket refill twice. A key's counters now pause until the clock catches up |
| D24 | **The circuit breaker judges Redis, not the node**: time-based 5 s window, no slow-call rule, bulkhead outside the breaker, warm-up ([design.md](notes/design.md#the-circuit-breaker-judges-redis-not-the-node)) | A 1 s stall, a 2× overload and a cold JVM each opened the circuit on a healthy Redis and degraded most checks |
| D25 | **Bearer tokens on the management port and the aggregator** (`TK_MANAGEMENT_TOKEN`, `AGGREGATOR_TOKEN`); health stays open | "Internal" was only a convention. Tokens make the ports safe without network policies; Compose also binds every port to `127.0.0.1` |
| D26 | **Dashboard login throttle is in-process** (5 failures per client, 30 in total, per 15 minutes) | ThrottleKit itself would make the login depend on a rule existing in the service it protects. Limit: one dashboard instance |
| D27 | **A 64 KiB body limit (`413`) and `400 cost_exceeds_limit`** | A 20 MB body was parsed in full before validation; a cost above the limit sent clients into an endless retry loop |
| D28 | **`StartupWarmUp` before readiness**, plus `RedisWarmUp` before the web server | The first check after every deploy took 190–240 ms, over the SDK's 50 ms timeout |
| D29 | **One shared Lettuce connection for checks; a small pool only for event pipelines** | Measured: a pool of 32 for checks degraded 46–73% of checks vs 0–11% (benchmarks.md §8) |
| D30 | **Rule lookups use an in-memory name set; a delete drops the cache entry synchronously** | 10,000 unknown rule names cost one query; a re-created rule is never served from the old copy |
| D31 | **Key revocation is evicted and announced after commit** | A request between the revoke and the commit could re-cache the key as valid for 60 s |

---

## 23. Future work

- **Redis Cluster** deployment and tests.
- **Hierarchical limits** (per user + per org + global) in one script, using the shared hash tag.
- **gRPC** decision API, benchmarked against HTTP/JSON.
- **Queueing leaky bucket** in the SDK (delay instead of reject).
- **Adaptive limits** that tighten when downstream latency rises.
- **Edge integration:** Envoy `ext_authz` or a Cloudflare Worker.
- **IETF `RateLimit` / `RateLimit-Policy` headers** alongside `X-RateLimit-*`.
- **Dashboard user accounts** (OIDC) instead of a single admin password.
- **Helm chart** for Kubernetes.
- **Multi-region** with documented accuracy trade-offs.
- **SDK local token reservation** (take N tokens at once, spend locally): the experiment script exists (`deploy/bench/reservation.mjs`) but has not been run.
- **More benchmarks:** sliding window, one hot identity, 3 nodes, end to end through the SDK, a soak run, and a repeat of everything on production-like hardware (benchmarks.md §12).
- **A shared login throttle** for several dashboard instances (the current one is per process).
- **Redis password/TLS and Redis Cluster** tests (supported through `REDIS_URL` and the hash-tag design, but not exercised by the suite).
- **Kubernetes manifests or a Helm chart**, with NetworkPolicies for the management port and the aggregator.
- **Enable CI** (`docs/ci/ci.yml` is written; it needs a token with the `workflow` scope).
- **A contract test** that checks the running API against `openapi.yaml`.

---

## 24. References

- Stripe Engineering — *Scaling your API with rate limiters*
- Cloudflare — *How we built rate limiting capable of scaling to millions of domains*
- Redis docs — Lua scripting (`EVAL`, `EVALSHA`, `SCRIPT LOAD`), Streams & consumer groups, Cluster hash tags, eviction policies
- IETF draft — *RateLimit header fields for HTTP*
- Resilience4j docs — CircuitBreaker, Bulkhead, TimeLimiter
- Spring Boot docs — Creating your own auto-configuration; virtual threads
- Turborepo docs, pnpm workspaces, Maven multi-module projects
- k6, Testcontainers, Toxiproxy, jqwik documentation
- This repository: [ALGORITHMS.md](ALGORITHMS.md), [benchmarks.md](notes/benchmarks.md), [design.md](notes/design.md), 
- Spring Boot 4.0 migration guide (modular starters, Jackson 3)
