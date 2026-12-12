# ThrottleKit — Product Documentation

> **Distributed rate limiting as a service.**
> Self-hosted, configured from a dashboard, used through a one-line middleware.

| | |
|---|---|
| **Status** | Phase 7 done (decision events, aggregator, live dashboard, simulator). Next: Phase 8, performance and hardening |
| **Repo type** | Monorepo (Java + TypeScript) |
| **Core stack** | Spring Boot 4.2 (Java 21, Maven) · Redis 7 + Lua · PostgreSQL 16 · Node.js (TypeScript) · Next.js · React |
| **Estimated build time** | 4–5 weeks at 6–8 hours/week |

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
21. [Benchmark plan](#21-benchmark-plan)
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
| Redis client | **Lettuce** | Non-blocking, `EVALSHA` support, cluster-aware |
| Rule storage | **PostgreSQL 16 + Flyway** | Durable rules, versioned schema migrations, audit trail |
| Data access | Spring JDBC (`JdbcClient`) **(added)** | A handful of simple tables, so JPA would be overkill |
| Rule cache | **Caffeine** | Sub-microsecond reads on the hot path |
| Cache invalidation | **Redis pub/sub** | Rule changes reach every node |
| Resilience | **Resilience4j** | Timeout, circuit breaker and bulkhead around Redis |
| Metrics | **Micrometer + Prometheus + Grafana** | Standard observability |
| Aggregator | **Node.js (TypeScript)** worker, `ioredis` **(added)** | Consumes the decision stream and powers the live dashboard |
| Dashboard | **Next.js 14+ (App Router)**, **React**, **Tailwind**, **Recharts** | Real-time charts and the rule editor |
| Live updates | **Server-Sent Events (SSE)** | Simpler than WebSockets for one-way data |
| Node SDK | **TypeScript**, **`undici`** for HTTP, published to **npm** | Fast keep-alive HTTP, real packaging experience |
| Spring starter | **Spring Boot auto-configuration + AOP** | Annotation-driven usage |

### 7.2 Testing and tooling

| Purpose | Technology |
|---|---|
| Java unit/integration tests | **JUnit 5**, **Testcontainers** (real Redis and Postgres), **jqwik** (property-based tests) |
| TS tests | **Vitest** |
| Network fault injection | **Toxiproxy** |
| Load testing | **k6** |
| Profiling | **JFR** / async-profiler |
| Packaging | **Docker Compose** (later: Helm, optional) |
| JS monorepo **(added)** | **pnpm workspaces + Turborepo** |
| Java monorepo **(added)** | **Maven** multi-module (parent POM + Maven wrapper) |
| SDK build **(added)** | **tsup** (dual ESM + CJS output with `.d.ts`) |
| SDK release **(added)** | **Changesets** (versioning + changelog for npm) |
| API contract **(added)** | **OpenAPI 3.1** spec + `openapi-typescript` for generated TS types |
| CI **(added)** | **GitHub Actions** with path filters |

---

## 8. Monorepo layout

### 8.1 Directory tree

```text
throttlekit/
├── apps/                                 # things that run as processes
│   ├── limiter-service/                  # Spring Boot (Maven module)
│   │   ├── src/main/java/dev/throttlekit/limiter/
│   │   │   ├── api/                      # REST controllers + DTOs
│   │   │   ├── algorithm/                # RateLimitAlgorithm + 4 implementations
│   │   │   ├── rules/                    # rule repo, cache, override resolution
│   │   │   ├── auth/                     # service-key filter
│   │   │   ├── events/                   # async decision event publisher
│   │   │   ├── resilience/               # Resilience4j config, fallback limiter
│   │   │   ├── simulate/                 # simulator
│   │   │   └── config/                   # @ConfigurationProperties
│   │   ├── src/main/resources/
│   │   │   ├── lua/                      # fixed_window.lua, sliding_window.lua, token_bucket.lua, leaky_bucket.lua
│   │   │   ├── db/migration/             # Flyway: V1__init.sql, V2__...
│   │   │   └── application.yml
│   │   ├── src/test/java/...             # Testcontainers config + tests
│   │   ├── pom.xml
│   │   ├── Dockerfile
│   │   └── package.json                  # thin wrapper so Turborepo can run Maven goals
│   ├── aggregator/                       # Node.js worker (TS)
│   │   ├── src/{consumer,stats,http}/
│   │   ├── test/
│   │   ├── Dockerfile
│   │   └── package.json
│   └── dashboard/                        # Next.js App Router
│       ├── app/{rules,keys,settings,api}/
│       ├── components/  lib/
│       ├── Dockerfile
│       └── package.json
│
├── packages/                             # things other code depends on
│   ├── contracts/                        # openapi.yaml + generated TS types
│   ├── sdk-node/                         # @yourscope/throttlekit-node
│   ├── spring-boot-starter/              # Maven module (throttlekit-spring-boot-starter)
│   ├── tsconfig/                         # shared tsconfig bases
│   └── eslint-config/                    # shared lint config
│
├── examples/                             # proof the SDKs work
│   ├── express-demo/                     # port 3002
│   └── spring-demo/                      # Maven module, port 8082
│
├── deploy/
│   ├── docker-compose.yml                # infra: redis, postgres, prometheus, grafana, toxiproxy
│   ├── docker-compose.apps.yml           # the three apps, for a full-stack run
│   ├── prometheus/prometheus.yml
│   ├── grafana/{dashboards,provisioning}/
│   ├── toxiproxy/toxiproxy.json
│   └── k6/{steady,spike,soak,boundary-burst}.js
│
├── docs/
│   ├── PRODUCT.md                        # this file
│   ├── design.md                         # tradeoffs + rejected options
│   ├── benchmarks.md                     # measured numbers
│   ├── diagrams/                         # PNGs used in the docs + src/ (Mermaid .mmd, HTML/SVG) to regenerate them
│   └── adr/                              # one file per architecture decision
│
├── scripts/mvn.mjs                       # cross-platform Maven wrapper launcher used by package.json scripts
├── scripts/render-diagrams.mjs           # pnpm docs:diagrams → re-renders docs/diagrams/*.png
├── .github/workflows/ci.yml              # GitHub Actions workflow (see docs/ci/README.md)
├── pom.xml                               # Maven parent/aggregator: modules, Java 21, shared versions
├── mvnw  /  mvnw.cmd  /  .mvn/           # Maven wrapper (pins Maven 3.9.12)
├── package.json                          # root scripts
├── pnpm-workspace.yaml
├── turbo.json
├── .nvmrc  /  .java-version
└── README.md
```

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
| Spring Boot | 4.2.0 | Jackson 3, modular starters. See §22 (D15) and ADR 0004 |
| Node.js | 22 | `.nvmrc` |
| pnpm | 11.23 | `packageManager` field |
| TypeScript | 5.9 | 6.0 isn't yet supported by openapi-typescript |
| ESLint | 9 | eslint-config-next's plugins don't support 10 yet |
| Next.js / React | 16 / 19 | Tailwind 4, Recharts 3 |

### 8.3 The shared contract

`packages/contracts/openapi.yaml` is the **single source of truth** for the HTTP API.

- **TypeScript:** `openapi-typescript` generates `src/generated/api.ts`, which is committed. `src/index.ts` re-exports friendly names (`CheckRequest`, `CheckResponse`, `Rule`, …). The SDK and the dashboard import from `@throttlekit/contracts`.
- **SDK publishing:** the SDK's `tsconfig.json` maps `@throttlekit/contracts` to its source, so `tsup` inlines those types into `dist/index.d.ts`. The published package therefore never depends on the private contracts package.
- **Java:** DTOs are hand-written as `record`s. A contract test in `limiter-service` checks that the running API matches the spec.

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

One workflow with path-filtered jobs, so a dashboard change doesn't run Java tests. It lives in `.github/workflows/ci.yml`; pushing a change to that folder needs a token with the `workflow` scope (see [docs/ci/README.md](ci/README.md)).

| Job | Runs when these change | Steps |
|---|---|---|
| `java` | `pom.xml`, `.mvn/**`, `apps/limiter-service/**`, `packages/spring-boot-starter/**`, `examples/spring-demo/**` | `./mvnw -B verify` (Testcontainers uses Docker on the runner) |
| `node` | TS apps/packages, lockfile, workspace config | `pnpm install --frozen-lockfile && pnpm turbo run lint typecheck test build` (Java modules filtered out) |
| `contracts` | `packages/contracts/**` | Regenerate types and fail if `git diff` is non-empty |
| `release` *(add in Phase 5)* | on `main` with a changeset | `pnpm release` (`changeset publish`) for the npm SDK |

---

## 9. Rate limiting algorithms

All four algorithms follow the same contract:

- They are written as a **Lua script**, loaded once at startup with `SCRIPT LOAD`, and called with `EVALSHA`. If Redis replies `NOSCRIPT` (for example after a restart), the service reloads the script and retries once.
- They use **one Redis key** per (rule, identity, algorithm).
- They take the time from **Redis `TIME`**, so every limiter node shares one clock. The simulator alone may pass in its own `now` (see §11.5).
- They return the same **5 values**: `{ allowed (0|1), remaining, retry_after_ms, reset_after_ms, now_ms }`. `now_ms` is the time the script used, so Java computes `resetAt` from Redis' clock, not its own.
- The bucket and sliding-window scripts compare with a tolerance of 10⁻⁶ units (`EPS`), so floating-point noise can't reject a request that exactly fits. Without it, a caller who waits exactly `retryAfterMs` could still be blocked. The property tests found this.
- **Time never goes backwards for a key.** If Redis' clock steps back (failover to a replica with a slower clock, an NTP correction), a script uses the latest time that key has seen, and a window older than the stored one counts as the stored one. Without this, the fixed window admitted a full limit again at every step (15 requests in 700 ms at limit 5) and the token bucket refilled tokens it had already handed out (issue 001). A key's counters simply pause until the clock catches up.
- **`retryAfterMs` is the real wait**: a caller who waits exactly that long is admitted. The sliding window used to return only the time until the next window starts when the current window alone was full, which was a lower bound and usually produced a second 429 (issue 007).
- They set a **TTL** on every key so idle identities don't use memory forever.

### 9.1 How rule fields map to algorithm parameters

A rule always has `limit_count` and `window_seconds`. `burst` is optional.

| Algorithm | Parameter 1 | Parameter 2 |
|---|---|---|
| Fixed window | `limit = limit_count` | `window_ms = window_seconds × 1000` |
| Sliding window counter | `limit = limit_count` | `window_ms = window_seconds × 1000` |
| Token bucket | `capacity = burst ?? limit_count` | `refill_per_sec = limit_count / window_seconds` |
| Leaky bucket | `capacity = burst ?? limit_count` | `leak_per_sec = limit_count / window_seconds` |

### 9.2 Choosing an algorithm

| Algorithm | Bursts? | Smooth output? | Memory/key | Accuracy | Best for |
|---|---|---|---|---|---|
| **Fixed window** | Yes, up to **2×** at window edges | No | 2 fields | Poor at edges | Internal tools; the demo baseline |
| **Sliding window counter** | Limited | Mostly | 3 fields | Very good (estimate) | **General public APIs (default)** |
| **Token bucket** | Yes, up to `capacity` | No | 2 fields | Exact | User-facing APIs, search, login |
| **Leaky bucket** | No (with small capacity) | Yes | 2 fields | Exact | Protecting a fragile downstream |

### 9.3 Fixed window (baseline, flawed on purpose)

**Idea:** count requests in fixed blocks of time, such as 12:00:00–12:00:59, and reset at the boundary.

**The flaw:**

![Fixed window boundary burst: 200 requests in about one second](diagrams/algo-fixed-window.png)

Build it first so you can **demonstrate** this flaw, then show the sliding window fixing it.

```lua
-- fixed_window.lua  (apps/limiter-service/src/main/resources/lua/)
-- Fixed window (baseline, flawed at window edges on purpose). See docs/PRODUCT.md §9.3.
-- KEYS[1] = rl:{<ruleUuid>:<identity>}:fw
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

### 9.4 Sliding window counter (recommended default)

**Idea:** keep the count for the **current** window and the **previous** one. Estimate the last 60 s by counting the previous window in proportion to how much of it still overlaps.

![Sliding window counter estimate](diagrams/algo-sliding-window.png)

The estimate assumes the previous window's requests were spread evenly. In practice that is accurate enough, and it uses only three numbers per key.

```lua
-- sliding_window.lua  (apps/limiter-service/src/main/resources/lua/)
-- Sliding window counter (recommended default). See docs/PRODUCT.md §9.4.
-- KEYS[1] = rl:{<ruleUuid>:<identity>}:sw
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

### 9.5 Token bucket

**Idea:** a bucket holds up to `capacity` tokens and refills at a steady rate. Each request takes `cost` tokens. If the bucket is empty, the request is blocked.

![Token bucket level over time](diagrams/algo-token-bucket.png)

**Lazy refill:** there is no timer. On each request the script works out how many tokens have accrued since the last one.

```lua
-- token_bucket.lua  (apps/limiter-service/src/main/resources/lua/)
-- Token bucket with lazy refill. See docs/PRODUCT.md §9.5.
-- KEYS[1] = rl:{<ruleUuid>:<identity>}:tb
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

### 9.6 Leaky bucket (meter variant)

**Idea:** think of a bucket with a hole in the bottom. Each request pours `cost` units of water in, and water drains out at a constant rate. If the request would overflow the bucket, it is rejected.

![Leaky bucket meter](diagrams/algo-leaky-bucket.png)

```lua
-- leaky_bucket.lua  (apps/limiter-service/src/main/resources/lua/)
-- Leaky bucket, meter variant. See docs/PRODUCT.md §9.6.
-- KEYS[1] = rl:{<ruleUuid>:<identity>}:lb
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

> **Honest note:** in this "meter" form, the leaky bucket admits the same requests as a token bucket of the same size. Its smoothing comes from configuration: set a **small `burst`** (for example 1–5) and requests can only arrive at roughly the leak rate. A real queueing leaky bucket (where requests wait instead of being rejected) belongs in the SDK and is listed under future work.

### 9.7 Java side: the strategy interface

```java
public interface RateLimitAlgorithm {
    Algorithm type();                                                         // FIXED_WINDOW, SLIDING_WINDOW, TOKEN_BUCKET, LEAKY_BUCKET
    Decision check(EffectiveLimit limit, String identity, int cost);          // production: Redis TIME
    Decision checkAt(EffectiveLimit limit, String identity, int cost, long nowMillis); // simulator + tests only
}

public record Decision(boolean allowed, long limit, long remaining, long retryAfterMs,
                       long resetAtEpochSeconds, long ruleVersion, boolean degraded) {}
```

`LuaRateLimitAlgorithm` holds the shared plumbing: build the key (`RedisKeys`), call `LuaScriptExecutor` (`EVALSHA`, with a `SCRIPT LOAD` and one retry on `NOSCRIPT`), and map the 5-value reply into a `Decision`. Each of the four subclasses only supplies its two parameters (§9.1). `RateLimitAlgorithms` looks implementations up by type and preloads all scripts at startup, best-effort, so the service still starts while Redis is down. Script SHAs are computed locally, so `EVALSHA` never needs a lookup first.

---

## 10. Data model

### 10.1 PostgreSQL (control plane)

`V1__init.sql`:

```sql
CREATE TABLE rate_rule (
  id              UUID         PRIMARY KEY,
  name            VARCHAR(120) NOT NULL UNIQUE,      -- the public ruleId; immutable after creation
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
  burst           INT,
  UNIQUE (rule_id, match_value)
);

CREATE TABLE api_credential (
  id              UUID         PRIMARY KEY,
  name            VARCHAR(120) NOT NULL,             -- e.g. 'orders-service'
  key_prefix      VARCHAR(12)  NOT NULL,             -- e.g. 'tk_live_9f2c', shown in UI
  key_hash        VARCHAR(128) NOT NULL UNIQUE,      -- SHA-256 hex of the full key; raw key never stored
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
  diff            JSONB,                             -- { "limit_count": [100, 200] }
  at              TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ON rule_audit (rule_id, at DESC);
-- V2: GET /v1/audit?ruleId=<name> filters by the name stored in the diff, so history survives a delete
CREATE INDEX ON rule_audit ((diff ->> 'rule'), at DESC, id DESC);
```

Additions to the original guide's schema: `description`, `CHECK` constraints, `burst` on overrides, and `key_prefix`, `scope` and `last_used_at` on credentials. See §22 for the reasons.

### 10.2 Override resolution

For a check with `identity = "key_8f2a91"` and `attributes = { tier: "enterprise" }`:

![Override resolution order](diagrams/override-resolution.png)

The algorithm and the failure mode always come from the rule. Overrides only change the numbers.

### 10.3 Redis (data plane)

| Key / channel | Type | Contents | TTL |
|---|---|---|---|
| `rl:{<ruleUuid>:<identity>}:fw` | HASH | `win`, `count` | 2 × window |
| `rl:{<ruleUuid>:<identity>}:sw` | HASH | `win`, `cur`, `prev` | 2 × window |
| `rl:{<ruleUuid>:<identity>}:tb` | HASH | `tokens`, `ts` | 2 × time to refill |
| `rl:{<ruleUuid>:<identity>}:lb` | HASH | `level`, `ts` | 2 × time to drain |
| `sim:<uuid>:...` | HASH | simulator scratch keys | 60 s |
| `rules.updated` | pub/sub channel | `{"ruleId":"...","version":8,"deleted":false}` | — |
| `keys.revoked` | pub/sub channel | `{"keyHash":"<sha-256 hex>"}`: drops a revoked key from every node's cache at once | — |
| `decisions` | STREAM | one entry per decision | capped with `MAXLEN ~ 1000000` |

**Key design notes**

- **Curly braces are a Redis Cluster hash tag.** Only the part inside `{...}` decides which shard a key lives on. Every script here touches one key, but using the tag from day one means a future multi-key script (such as hierarchical limits) will still work on a cluster.
- **The algorithm suffix** (`:tb`, `:sw` and so on) stops a rule that switches algorithm from reading the old state in the wrong shape.
- **Identity validation:** 1–128 characters from `[A-Za-z0-9._:@/-]`. Anything else is rejected with `400`. The SDK can SHA-256 long or unusual identities before sending them. This caps key size and blocks `{`/`}` injection into the hash tag.
- **Redis config:** `maxmemory-policy volatile-ttl` (every key has a TTL, so Redis evicts the ones closest to expiry first).

**Decision stream entry:**

```text
XADD decisions MAXLEN ~ 1000000 *
  rule public-api-default  id key_8f2a91  ok 0  rem 0  cost 1  lat_us 812  node limiter-1  ts 1764932448123
```

---

## 11. API reference

All endpoints are JSON over HTTP. Authentication is `Authorization: Bearer <service key>`.

| Scope | Can call |
|---|---|
| `CHECK` | `POST /v1/check` |
| `ADMIN` | everything under `/v1/rules`, `/v1/keys`, `/v1/audit` |

### 11.1 `POST /v1/check` — make a decision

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
| `ruleId` | string | yes | Rule name |
| `identity` | string | yes | 1–128 chars, `[A-Za-z0-9._:@/-]` |
| `cost` | integer | no (default 1) | 1 – 1000 |
| `attributes.tier` | string | no | Used to match `tier:` overrides |

**Response `200 OK`**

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
| `retryAfterMs` | If blocked, how long to wait. `0` if allowed |
| `ruleVersion` | Rule version used, useful when debugging propagation |
| `degraded` | `true` if this decision came from the failure policy or the local fallback, not Redis |

**Errors**

| Status | `error` | When |
|---|---|---|
| 400 | `invalid_request` | Bad identity, cost out of range, missing fields |
| 400 | `cost_exceeds_limit` | `cost` is more than the rule's limit (windows) or burst/capacity (buckets) for this identity, so it could never be admitted. Retrying won't help |
| 401 | `unauthorized` | Missing, unknown or revoked service key |
| 403 | `forbidden` | Key lacks the needed scope |
| 404 | `rule_not_found` | Unknown `ruleId` |
| 409 | `rule_disabled` | Rule exists but is disabled (the SDK treats this as allow) |
| 413 | `payload_too_large` | Request body over 64 KiB (`throttlekit.http.max-body-size`) |
| 503 | `service_unavailable` | Redis (or, on a cold cache, Postgres) is unreachable. Phase 4 replaces the Redis case with the rule's failure policy |

Error body shape (used by every endpoint):

```json
{ "error": "rule_not_found", "message": "No rule named 'payments-strict2'", "requestId": "01JE..." }
```

### 11.2 Rules (admin)

| Method | Path | Purpose |
|---|---|---|
| `GET` | `/v1/rules` | List rules (with overrides) |
| `GET` | `/v1/rules/{name}` | Get one rule |
| `POST` | `/v1/rules` | Create a rule |
| `PUT` | `/v1/rules/{name}` | Replace a rule. Bumps `version`, writes audit, publishes `rules.updated` |
| `PATCH` | `/v1/rules/{name}/enabled` | Enable or disable |
| `DELETE` | `/v1/rules/{name}` | Delete |
| `POST` | `/v1/rules/{name}/simulate` | Run a synthetic traffic pattern |
| `GET` | `/v1/audit?ruleId=&limit=` | Audit log |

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

Responses carry `ETag: "<version>"`. `PUT` accepts an optional `If-Match: <version>` header and returns `412 version_mismatch` if someone else changed the rule first. Creating a name that exists returns `409 rule_exists`. The name can't be changed by `PUT`. This prevents two dashboard users silently overwriting each other.

### 11.3 Service keys (admin)

| Method | Path | Purpose |
|---|---|---|
| `GET` | `/v1/keys` | List keys (prefix, name, scope, last used, revoked) |
| `POST` | `/v1/keys` | Create a key. **The full key is returned once and never again** |
| `POST` | `/v1/keys/{id}/revoke` | Revoke |

### 11.4 Stats and live stream (aggregator, port 8090)

| Method | Path | Returns |
|---|---|---|
| `GET` | `/stats/summary?window=15m` | allowed/s, blocked/s, p50/p99 latency, Redis health |
| `GET` | `/stats/timeseries?window=15m&step=5s` | Points for the live chart |
| `GET` | `/stats/top-throttled?ruleId=&limit=10` | Top blocked identities with counts and % |
| `GET` | `/stream` | SSE feed of 1-second rollups |

SSE event example:

```text
event: tick
data: {"ts":1764932448,"allowed":4812,"blocked":137,"p50Ms":0.8,"p99Ms":3.9,"byRule":{"public-api-default":{"allowed":4100,"blocked":120}}}
```

> The original guide listed `/v1/stats/top-throttled` and `/v1/stream` on the limiter. Here they move to the **aggregator**, which is the component that actually holds that data. That keeps the limiter focused on decisions. See §22.

### 11.5 Simulator

`POST /v1/rules/{name}/simulate`

```json
{
  "draft": { "algorithm": "TOKEN_BUCKET", "limitCount": 20, "windowSeconds": 60, "burst": 5 },
  "pattern": { "requests": 30, "overSeconds": 10, "shape": "UNIFORM" }
}
```

`draft` is optional. If you leave it out, the saved rule is used. `shape` is one of `UNIFORM`, `BURST_START`, `BOUNDARY_ATTACK` or `RANDOM`.

The simulator runs the **real Lua scripts** against throwaway `sim:` keys and passes a synthetic `now` for each request. That means what you see is exactly what production would do. Response:

```json
{
  "allowed": 20, "blocked": 10, "firstBlockAt": 21,
  "timeline": [ { "tMs": 0, "allowed": true, "remaining": 19 }, ... ]
}
```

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

**Publishing:** `./mvnw -pl packages/spring-boot-starter -am install` puts it in Maven Local. For GitHub Packages, add a `distributionManagement` repository `https://maven.pkg.github.com/<owner>/<repo>` and a token with `write:packages` in `~/.m2/settings.xml`, then `./mvnw -pl packages/spring-boot-starter -am deploy`.

---

## 13. Dashboard

### 13.1 Pages

| Route | Purpose | Data source |
|---|---|---|
| `/` (Live) | Live chart, decisions/s, p50/p99, Redis health, top throttled | Aggregator SSE + `/stats/*` |
| `/rules` | List rules, enable/disable | `GET /v1/rules` |
| `/rules/new`, `/rules/[name]` | Rule editor + simulator + audit history | `/v1/rules`, `/simulate`, `/v1/audit` |
| `/keys` | Create/revoke service keys (show full key once) | `/v1/keys` |
| `/settings` | Connection health, links to Grafana | `/actuator/health` |

### 13.2 Live view

As built, during a k6 run (mixed traffic: normal callers, three bots, a login burst):

![Dashboard live view](screenshots/dashboard-live.png)

- The chart loads the last 15 minutes from `/stats/timeseries`, then adds one point per second from the SSE `tick`.
- Tiles: allowed/s and throttled/s (10 s average), p50/p99 decision latency (60 s), and a degraded-decisions tile that appears only when the failure policy is active.
- Health pills: limiter, Redis, circuit breaker and aggregator, from `/api/health`.
- Top throttled: from the aggregator's per-minute heavy-hitter sketches (Space-Saving, bounded memory), filterable by rule.

<details><summary>Original mockup</summary>

![Dashboard live view mockup](diagrams/dashboard-live.png)

</details>

### 13.3 Rule editor

As built: the `login` rule's draft switched to fixed window, simulating a boundary attack (30 requests over 10 s). The fixed window lets **20** through, twice the limit of 10. The same draft as a sliding window lets 10 through.

![Rule editor and simulator](screenshots/dashboard-rule-editor.png)

- Saves send `If-Match`, so a stale edit shows the 412 message instead of overwriting.
- The simulator previews the form's **unsaved** values (`draft`), using the real Lua scripts and synthetic time under throwaway `sim:` keys. A new rule must be saved once before it can be simulated.
- Below the editor: the rule's audit history.

<details><summary>Original mockup</summary>

![Rule editor and simulator mockup](diagrams/dashboard-rule-editor.png)

</details>

### 13.4 How the dashboard talks to the backend

- The browser **never** holds a service key. Pages call Next.js **route handlers** (`app/api/...`), which run on the server and add the `ADMIN` key from an environment variable.
- The live feed works the same way: `app/api/stream/route.ts` opens the aggregator's SSE and pipes it to the browser.
- **v1 auth:** a single admin password (`DASHBOARD_PASSWORD`). Signing in sets an HMAC-signed, HTTP-only, `SameSite=Strict` cookie, valid for 12 hours (`SESSION_SECRET`, at least 16 characters; set `SESSION_COOKIE_SECURE=true` behind HTTPS). With `DASHBOARD_PASSWORD` empty there is no login and every page shows a warning banner: local development only. Proper user accounts (OIDC) are future work.
- Every `/api/*` route handler checks the session before calling the limiter or aggregator.

---

## 14. Failure handling

### 14.1 What happens when Redis has a problem

![Failure handling when Redis has a problem](diagrams/failure-handling.png)

**Local fallback limiter:** a Caffeine-backed, in-memory token bucket on each node, whatever the rule's algorithm. It uses `limit ÷ throttlekit.fallback.node-count` (capacity and refill rate, at least 1), so a fleet of 3 nodes still roughly respects the limit while Redis is away. Fail-open therefore means "limited less precisely", not "not limited at all". It measures time with a monotonic clock, and its buckets are dropped when the circuit closes again, so the next outage starts fresh.

**While disconnected, Lettuce rejects commands instead of queueing them** (`DisconnectedBehavior.REJECT_COMMANDS`). Queueing would make every check wait out the timeout during an outage, then replay a flood of stale checks on reconnect. Lettuce still reconnects and re-subscribes pub/sub in the background.

**The service starts even when Redis is down.** Scripts load on first use, and the pub/sub subscription is started after startup and retried with backoff (0.5 s → 30 s).

**Measured** (`RedisChaosTest`, Redis really stopped and restarted behind Toxiproxy): `FAIL_OPEN` keeps answering from the fallback (4 of 5 allowed at limit 4), `FAIL_CLOSED` blocks with `retryAfterMs = 1000`, the circuit opens and shows in `/actuator/prometheus`, and recovery is automatic **1.1–3.3 s** after Redis is back. With 300 ms of injected latency, every check still answers in under 250 ms (50 ms script timeout, then the failure policy).

### 14.2 Resilience4j settings (starting values)

| Setting | Value | Why |
|---|---|---|
| Script timeout (`EVAL`/`EVALSHA`) | **50 ms** (`throttlekit.redis.script-timeout`) | Way above normal (~1 ms), way below user-noticeable |
| Other Redis commands | **1 s** (`spring.data.redis.timeout`) | Connection handshake, pub/sub, `SCRIPT LOAD`, `PUBLISH`. A 50 ms handshake timeout couldn't connect over a slightly slow network |
| Circuit breaker window | last **5 s** (time-based), evaluated from **100** calls | Means the same at 500 and 15,000 checks/s. The first version used "last 100 calls": at 5k checks/s that is 20 ms, so a 1 s stall opened the circuit (ADR 0003) |
| Failure-rate threshold | **50 %** of calls failed (timeout or error) | No slow-call rule: the 50 ms timeout already turns a slow Redis into failures, and calls that were slow *without* timing out were waiting in the JVM (cold start), not on Redis (ADR 0003) |
| Open-state wait | **5 s**, then half-open automatically | Stop hammering a sick Redis; recover without waiting for traffic |
| Half-open probes | **10** calls | Small probe avoids thundering herd on recovery |
| Bulkhead (semaphore) | **500** concurrent Redis calls, **outside** the breaker | Caps pile-up; the excess gets the failure policy. A full bulkhead is node overload, so it is **not** recorded as a Redis failure: when it was, a 2x overload spike opened the circuit and degraded ~100% of checks (ADR 0003) |
| Warm-up | **2,000** script calls before the web server starts (`throttlekit.redis.warm-up-calls`), then 300 real HTTP requests to itself and the whole decision path on throwaway rules, all before readiness (`throttlekit.warm-up.http-requests`) | A cold JVM timed out ~120 of its first checks; with the warm-up, 0-5. The first *authenticated* check took 190-240 ms (key lookup, JSON, controller, metrics); now median 20 ms, max 26 ms over 10 starts |
| Health indicator | reports the circuit, **never DOWN** | An open circuit means degraded, not down: failing health would get healthy pods restarted during a Redis outage |

### 14.3 Failure catalogue

| Failure | Impact | Mitigation |
|---|---|---|
| Redis down | No decisions | Per-rule fail-open/closed, circuit breaker, local fallback |
| Redis slow | Latency inflation | 50 ms timeout, bulkhead, slow calls count as failures |
| Postgres down | Can't edit rules | Data plane keeps serving from cached rules; admin API returns 503 |
| Clock skew between nodes | Wrong refill maths | All scripts use Redis `TIME`, never the app clock |
| Hot key (one identity, huge traffic) | One Redis shard overloaded | Future: SDK local token reservation; key splitting |
| Memory growth | Redis OOM | TTL on every key, identity length cap, `volatile-ttl` eviction |
| Missed pub/sub message | Stale rule on one node | Version check + 60 s cache expiry |
| Rule update storm | Cache churn | Versioned rules; reload only when version increases |
| Redis restart flushes scripts | `NOSCRIPT` errors | Catch, `SCRIPT LOAD`, retry once |
| Decision queue full | Analytics lose events | Drop and count (`events_dropped_total`). **Never block a decision for analytics** |
| Aggregator down | Dashboard goes blank | Decisions unaffected; stream buffers up to `MAXLEN` |
| ThrottleKit unreachable from app | App can't check | SDK `onError` policy |

---

## 15. Security

| Area | Approach |
|---|---|
| Service keys | `tk_live_` + 43 random base62 characters (~256 bits). Stored as **SHA-256** (fine for high-entropy random keys and fast enough for the hot path; bcrypt would add ~50 ms per check). Validated keys are cached for 60 s, and a revocation is announced on `keys.revoked`, so it applies on every node at once. `last_used_at` is written at most once a minute per key, off the request thread. |
| Key display | The full key is shown **once** at creation. After that, only `key_prefix` is shown. |
| Scopes | `CHECK` keys can't change rules. `ADMIN` keys are only held by the dashboard server. |
| Input validation | Identity charset and length, cost range (and `cost` ≤ the rule's limit: `cost_exceeds_limit`), rule field `CHECK` constraints. Unknown JSON fields are rejected. Request bodies over **64 KiB** get `413` before they are read (a 20 MB body used to be parsed in full first). |
| Dashboard | Admin key stays server-side. HTTP-only, `SameSite=Strict` session cookie. Login guesses are limited to **5 failures per client and 30 in total per 15 minutes**, counting guesses still being checked, so parallel guesses can't all get through (in-process: one instance). Security headers: `frame-ancestors 'none'` / `X-Frame-Options: DENY`, `nosniff`, `Referrer-Policy`, `Permissions-Policy`; no `X-Powered-By`. |
| Aggregator | With `AGGREGATOR_TOKEN` set, `/stats/*` and `/stream` need `Authorization: Bearer <token>` (the dashboard's proxy sends it). `/health` and `/metrics` (counters and lag) stay open for probes and Prometheus. Without a token the port must be kept internal. |
| Limiter management port | With `TK_MANAGEMENT_TOKEN` set, `/actuator/prometheus`, `/metrics` and `/circuitbreakers` need `Authorization: Bearer <token>` (Prometheus sends it with `authorization.credentials`); `/actuator/health/**` stays open for liveness and readiness probes. Without a token the port is open: keep it on an internal network (only Prometheus should reach it). |
| Audit | Every rule change is written to `rule_audit` with actor and diff. |
| Transport | Plain HTTP for local dev; TLS terminated at a proxy or ingress in any shared environment. |
| Redis/Postgres | Not exposed outside the Docker network; passwords from env. In the bundled Compose files every port is published on `127.0.0.1` only, because Redis has no password and the dev keys are public. |

---

## 16. Observability

### 16.1 Metrics (Prometheus, via Micrometer)

| Metric | Type | Labels |
|---|---|---|
| `throttlekit_decisions_total` | counter | `rule`, `outcome` (`allowed`/`blocked`), `degraded` |
| `throttlekit_decision_seconds` | histogram | `rule`, `algorithm` (includes Redis or the fallback) |
| `throttlekit_redis_seconds` | histogram | `script` |
| `throttlekit_redis_errors_total` | counter | `reason` (`timeout`/`error`/`circuit_open`/`bulkhead_full`) |
| `throttlekit_fallback_decisions_total` | counter | `rule`, `mode` |
| `throttlekit_rule_cache_reloads_total` | counter | `reason` (`load` = miss or periodic refresh, `pubsub` = change message) |
| `cache_gets_total`, `cache_size`, … | (Caffeine) | `cache="rules"` |
| `throttlekit_decision_events_dropped_total` | counter | — (queue full or Redis unavailable) |
| `throttlekit_decision_events_written_total`, `_failed_total`, `throttlekit_decision_events_queued` | counter / gauge | — |
| `resilience4j_circuitbreaker_state` | gauge | (from Resilience4j) |
| `throttlekit_aggregator_lag_entries` | gauge | (aggregator, `/metrics`: entries not yet delivered to the group, from `XINFO GROUPS`) |
| `throttlekit_aggregator_events_total`, `_errors_total`, `_connected` | counter / gauge | (aggregator) |

> Keep the label cardinality low. **Never** put `identity` in a Prometheus label, because millions of identities would mean millions of time series. Per-identity data lives only in the aggregator.

### 16.2 Grafana dashboards (provisioned from `deploy/grafana/`)

1. **Service health:** decisions/s, p50/p99, error rate, circuit state.
2. **Redis:** script latency, errors, memory (add `redis_exporter` if wanted).
3. **Rules:** allowed vs blocked per rule.

### 16.3 Logs

Structured JSON logs with `requestId`. Individual decisions are **not** logged; that is the stream's job. Log rule changes, circuit state changes and startup script loading.

---

## 17. Configuration reference

### 17.1 Limiter service (`application.yml` / env)

| Property | Env | Default |
|---|---|---|
| `server.port` | `PORT` | `8080` |
| `management.server.port` | — | `8081` |
| `spring.threads.virtual.enabled` | — | `true` |
| `spring.datasource.url` | `DB_URL` | `jdbc:postgresql://localhost:5432/throttlekit` |
| `spring.data.redis.url` | `REDIS_URL` | `redis://localhost:6379` |
| `spring.data.redis.timeout` | — | `1s` (everything except the rate-limit scripts) |
| `throttlekit.redis.script-timeout` | — | `50ms` (hot path: `EVAL`/`EVALSHA`) |
| `throttlekit.redis.warm-up-calls` | — | `2000` (script calls before the web server starts; `0` turns it off) |
| `throttlekit.warm-up.http-requests` | — | `300` (requests the node sends to itself before reporting ready; `0` turns it off) |
| `throttlekit.redis.share-connection` | — | `true` (one multiplexed connection for the hot path; `false` borrows pooled connections per command. Measured: the pool was clearly worse, see design.md) |
| `throttlekit.http.max-body-size` | — | `64KB` (larger request bodies get `413`) |
| `throttlekit.management.token` | `TK_MANAGEMENT_TOKEN` | empty: open. If set, the actuator endpoints except health need it as a bearer token |
| `server.tomcat.accept-count` | — | `1000` (listen backlog; the default 100 refused connections under a load test) |
| `throttlekit.rules.cache-ttl` | — | `60s` |
| `throttlekit.fallback.node-count` | `TK_NODE_COUNT` | `1` |
| `throttlekit.events.queue-size` | — | `10000` |
| `throttlekit.events.stream-maxlen` | — | `1000000` |
| `throttlekit.bootstrap-admin-key` | `TK_BOOTSTRAP_ADMIN_KEY` | — (creates an ADMIN key on first start if no keys exist) |

### 17.2 Aggregator

| Env | Default |
|---|---|
| `PORT` | `8090` |
| `REDIS_URL` | `redis://localhost:6379` |
| `STREAM_KEY` / `CONSUMER_GROUP` | `decisions` / `aggregator` |
| `RETENTION_MINUTES` | `15` |
| `AGGREGATOR_TOKEN` | empty: open. If set, `/stats/*` and `/stream` need it as a bearer token |

### 17.3 Dashboard

| Env | Purpose |
|---|---|
| `LIMITER_URL` | e.g. `http://localhost:8080` |
| `LIMITER_MANAGEMENT_URL` | e.g. `http://localhost:8081` (actuator health; was guessed from `LIMITER_URL` before, issue 008) |
| `AGGREGATOR_URL` | e.g. `http://localhost:8090` |
| `AGGREGATOR_TOKEN` | Bearer token sent to the aggregator (same value as the aggregator's) |
| `GRAFANA_URL` | Link on the Settings page |
| `TK_ADMIN_KEY` | ADMIN-scope service key (server-side only) |
| `DASHBOARD_PASSWORD` | v1 login |
| `SESSION_SECRET` | Cookie signing |

---

## 18. Local development

### 18.1 Prerequisites

- **JDK 21** (Temurin). The build refuses older JDKs. Set `JAVA_HOME` to it
- Node.js 22 + pnpm 11 (`corepack enable`)
- Maven is optional: the repo ships the Maven wrapper (`mvnw` / `mvnw.cmd`)
- Docker Desktop
- k6 (for load tests)

### 18.2 First run

```bash
git clone <repo> throttlekit && cd throttlekit
pnpm install
pnpm infra:up                 # Redis, Postgres, Prometheus, Grafana, Toxiproxy
./mvnw -pl apps/limiter-service spring-boot:run     # Windows: mvnw.cmd
# or, with throwaway containers instead of docker compose:
# ./mvnw -pl apps/limiter-service spring-boot:test-run
pnpm --filter aggregator dev
pnpm --filter dashboard dev
# open http://localhost:3000
```

### 18.3 `deploy/docker-compose.yml` (infra)

```yaml
services:
  redis:
    image: redis:7-alpine
    command: ["redis-server", "--maxmemory", "512mb", "--maxmemory-policy", "volatile-ttl"]
    ports: ["6379:6379"]
    healthcheck: { test: ["CMD", "redis-cli", "ping"], interval: 5s }

  postgres:
    image: postgres:16-alpine
    environment:
      POSTGRES_DB: throttlekit
      POSTGRES_USER: throttlekit
      POSTGRES_PASSWORD: throttlekit
    ports: ["5432:5432"]
    healthcheck: { test: ["CMD", "pg_isready", "-U", "throttlekit"], interval: 5s }

  toxiproxy:
    image: ghcr.io/shopify/toxiproxy:2.9.0
    ports: ["8474:8474", "26379:26379"]   # point the limiter at 26379 to inject faults

  prometheus:
    image: prom/prometheus:latest
    volumes: ["./prometheus/prometheus.yml:/etc/prometheus/prometheus.yml:ro"]
    ports: ["9090:9090"]
    extra_hosts: ["host.docker.internal:host-gateway"]

  grafana:
    image: grafana/grafana:latest
    environment: { GF_SECURITY_ADMIN_PASSWORD: admin }
    volumes: ["./grafana/provisioning:/etc/grafana/provisioning:ro", "./grafana/dashboards:/var/lib/grafana/dashboards:ro"]
    ports: ["3001:3000"]
```

### 18.4 Common commands

| Task | Command |
|---|---|
| Build everything | `pnpm build` |
| Test everything | `pnpm test` |
| Java only | `./mvnw verify` |
| One Java module | `./mvnw -pl apps/limiter-service -am verify` |
| One TS package | `pnpm --filter @yourscope/throttlekit-node test` |
| Regenerate API types | `pnpm contracts:gen` |
| Load test | `k6 run deploy/k6/steady.js` |
| Reset infra | `pnpm infra:down && pnpm infra:up` |

---

## 19. Testing strategy

![Testing pyramid](diagrams/testing-pyramid.png)

### 19.1 Must-have tests

| Test | Asserts |
|---|---|
| **Race proof (Phase 1)** | Naive `GET`+`INCR`: 1,000 parallel requests at limit 100 → **more than 100** allowed (expected to fail) |
| **Race fixed (Phase 2)** | Same test against each Lua algorithm → **exactly 100** allowed |
| **Property: bound** (jqwik) | For any random timeline of requests, allowed count in any window ≤ theoretical bound for that algorithm. Also: blocked ⇒ `retryAfterMs > 0`, and retrying after exactly `retryAfterMs` succeeds |
| **Time travel** | Passing `now` explicitly gives deterministic results at window edges |
| **Boundary burst** | Fixed window allows ~2× at the edge; sliding window does not |
| **Propagation** | Two limiter instances; update a rule on one; the other uses the new limit within 1 s |
| **Missed pub/sub** | Block pub/sub; rule still refreshes within cache TTL |
| **Chaos: Redis stop** | FAIL_OPEN rule → fallback decisions (`degraded=true`); FAIL_CLOSED → blocked; on restart → normal |
| **NOSCRIPT** | `SCRIPT FLUSH` mid-test; next call still succeeds |
| **Toxiproxy latency** | 200 ms latency → timeouts → circuit opens → metrics show it |
| **SDK** (Vitest) | Headers set, 429 body, timeout → `onError`, 503 on fail-closed |
| **Starter** | SpEL key resolution; 429 mapping via `@ControllerAdvice` |
| **Contract** | Running API matches `openapi.yaml` |

### 19.2 Theoretical bounds (for property tests)

| Algorithm | Max allowed in any period of length `W` |
|---|---|
| Fixed window | `2 × limit` (across a boundary) |
| Sliding window counter | `limit` within each fixed window, and `2 × limit` in any span of window length. The weighted estimate assumes the previous window was evenly spread. If its traffic was bunched at its end, a span can hold up to 2×. Random timelines stay close to `limit`. |
| Token bucket | `capacity + rate × W` |
| Leaky bucket | `capacity + rate × W` |

---

## 20. Build roadmap

Each phase ends with a **"Done when"** check. Don't move on until it passes.

### Phase 0 — Monorepo skeleton (days 1–2)

- [x] `git init`; add `.gitignore`, `.editorconfig`, `.nvmrc`, `.java-version`
- [x] Root `package.json`, `pnpm-workspace.yaml`, `turbo.json`
- [x] Maven wrapper, root `pom.xml` (parent + modules), `scripts/mvn.mjs`
- [x] Empty `apps/limiter-service` (Spring Boot parent; Web, Actuator, JDBC, Flyway, Postgres, Data Redis, Validation)
- [x] Empty `apps/aggregator`, `apps/dashboard` (`create-next-app`), `packages/sdk-node`, `packages/contracts`, `packages/spring-boot-starter`
- [x] `deploy/docker-compose.yml`
- [x] GitHub Actions CI with `java`, `node`, `contracts` and `docker` jobs *(`.github/workflows/ci.yml`; pushing it needs a token with the `workflow` scope)*

**Done when:** `pnpm infra:up` starts the infrastructure, `pnpm build` builds every module and CI is green.

### Phase 1 — The naive limiter, wrong on purpose (days 3–4)

- [x] `NaiveLimiter`: `GET` → compare → `INCR` with `EXPIRE` → `NaiveFixedWindowLimiter` in `apps/limiter-service/.../limiter/naive/`
- [x] Concurrency test: 1,000 virtual threads, limit 100 → `NaiveLimiterRaceTest` (plus a deterministic two-thread interleaving test)

**Done when:** you have a test that **proves** it over-admits. Keep it in the repo as `NaiveLimiterRaceTest`, because it justifies everything after it.

**Result:** ✅ 1,000 concurrent requests at limit 100 admitted **490, 510, 636 and 549** across four runs, about 5–6× the limit. See [design.md](design.md#atomicity-check-then-act-vs-one-atomic-script).

### Phase 2 — Atomic algorithms in Lua (weeks 1–2)

- [x] `LuaScriptExecutor` (load at startup, `EVALSHA`, reload on `NOSCRIPT`)
- [x] `fixed_window.lua` → `sliding_window.lua` → `token_bucket.lua` → `leaky_bucket.lua`
- [x] `RateLimitAlgorithm` interface + 4 implementations
- [x] Testcontainers tests per algorithm with injected `now`
- [x] jqwik property tests (§19.2)
- [x] Race test now admits exactly 100 for every algorithm

**Done when:** all four algorithms pass unit, integration and property tests.

**Result:** ✅ The same 1,000-request burst admits **exactly 100** for all four algorithms (naive limiter: 490–1,000). 50 tests in `limiter-service`, including 4 jqwik properties at 250 random timelines each. The property tests caught a real bug, where a caller waiting exactly `retryAfterMs` could still be blocked by float noise. See [design.md](design.md).

### Phase 3 — Decision API and rule management (week 2)

- [x] Flyway `V1__init.sql` (§10.1)
- [x] Write `packages/contracts/openapi.yaml` for `/v1/check` and `/v1/rules`
- [x] `POST /v1/check` with validation and error shapes
- [x] Rule CRUD + overrides + audit + `If-Match` versioning
- [x] Caffeine rule cache + `rules.updated` publish/subscribe + 60 s expiry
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

**Result:** ✅ Full stack (limiter jar, aggregator, production dashboard build, Redis and Postgres) under a mixed k6 load (`deploy/k6/demo-mixed.js`): the Live view updated every second over SSE, showing ~1,500 allowed/s and up to ~550 throttled/s, with the three bots at the top of "top throttled" (screenshot in §13.2). In the editor, the simulator showed the boundary attack letting 20 through on a fixed window and 10 on a sliding window. Tests: 113 in `limiter-service`, 17 in the aggregator (including real-Redis consumer tests).

### Phase 8 — Performance and hardening (weeks 4–5)

- [ ] k6 scripts: steady, spike, soak, boundary-burst
- [ ] Profile with JFR; remove allocations from the hot path (reuse arg arrays, avoid string concatenation in key building where possible)
- [ ] Experiment: SDK local token reservation (take 10 at once, spend locally) and measure the accuracy-vs-latency trade-off
- [ ] Security review against §15
- [ ] Write `docs/design.md`, `docs/benchmarks.md` and ADRs
- [ ] README with a demo GIF, architecture diagram and quick start

**Done when:** you can state measured throughput, p50/p99 and memory per million keys, and defend them.

### Timeline at a glance

![Build roadmap Gantt chart](diagrams/roadmap.png)

---

## 21. Benchmark plan

Run every benchmark on the same machine and write the specs (CPU, RAM, OS) into `docs/benchmarks.md`.

| Scenario | Throughput | p50 | p99 | Notes |
|---|---|---|---|---|
| Single node, token bucket, 50k identities | ____/s | ____ ms | ____ ms | |
| Single node, sliding window, 50k identities | ____/s | ____ ms | ____ ms | |
| Single node, 1 hot identity | ____/s | ____ ms | ____ ms | Hot-key behaviour |
| 3 nodes, 1 Redis | ____/s | ____ ms | ____ ms | |
| Through Express SDK | ____/s | ____ ms | ____ ms | End-to-end |
| SDK with local reservation | ____/s | ____ ms | ____ ms | Accuracy loss: ____ % |
| Redis memory per 1M keys (per algorithm) | — | — | — | ____ MB |

**Demo script (5 minutes):**

1. k6 steady load. Show the live dashboard and Grafana.
2. Boundary-burst attack against a fixed-window rule: about 2× gets through. Switch the rule to sliding window in the dashboard, rerun, and the attack is blocked. No restart.
3. `docker stop redis` mid-test. The fail-open rule keeps serving in degraded mode and the fail-closed rule blocks. `docker start redis` and everything recovers on its own.
4. Show the audit log of the rule change.

---

## 22. Design decisions

These are short ADRs: what was decided and why. Several of them clarify points the original guide left open or inconsistent.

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
