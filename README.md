# ThrottleKit

**Distributed rate limiting as a service.** Self-hosted, configured from a dashboard, used through a one-line middleware.

- Atomic, race-free limits in Redis (Lua): **fixed window, sliding window, token bucket, leaky bucket**
- Rules managed at runtime (Postgres), propagated to every node in under a second, versioned and audited
- Per-rule **fail-open / fail-closed** policy, a local fallback limiter and a circuit breaker around Redis
- Live dashboard (Next.js) with a **simulator**, plus Prometheus and Grafana
- **Node SDK** (Express middleware) and **Spring Boot starter** (`@RateLimit`), or plain HTTP

> **Status:** Phases 0–8 are done: the limiter, SDKs, aggregator, dashboard, hardening (clock-skew-safe scripts, resilient circuit breaker, tokens and limits on every endpoint, start-up warm-up) and the move to Spring Boot 4.2. 150 limiter tests, 23 starter, 28 SDK, 22 aggregator and 8 dashboard tests pass. Open items (hot-key, multi-node and soak benchmarks, SDK token reservation, a committed CI workflow) are listed in [docs/HANDOVER.md §11](docs/HANDOVER.md#11-known-limitations) and [docs/notes/benchmarks.md §12](docs/notes/benchmarks.md#12-not-measured-yet).

![ThrottleKit system overview](docs/diagrams/architecture.png)

**New here?** Read [docs/DEMO.md](docs/DEMO.md) (what it is, in plain language, with a 20-minute demo), then [docs/PRODUCT.md](docs/PRODUCT.md). **Handing it to a client?** [docs/HANDOVER.md](docs/HANDOVER.md).

---

## Contents

1. [How it works](#how-it-works)
2. [What it looks like](#what-it-looks-like)
3. [Repository layout](#repository-layout)
4. [How the parts depend on each other](#how-the-parts-depend-on-each-other)
5. [Prerequisites](#prerequisites)
6. [Quick start](#quick-start)
7. [Everyday commands](#everyday-commands)
8. [Local URLs and ports](#local-urls-and-ports)
9. [Configuration](#configuration)
10. [Testing](#testing)
11. [Documentation map](#documentation-map)

---

## How it works

Every check is one atomic Lua script in Redis, so limits hold across any number of app servers:

![Request lifecycle of POST /v1/check](docs/diagrams/request-lifecycle.png)

1. An app asks `POST /v1/check { ruleId, identity, cost }` (directly, or through an SDK).
2. The limiter authenticates the key (cached), finds the rule (cached, refreshed when it changes), resolves overrides (`key:` › `tier:` › default) and runs the rule's algorithm in **one Redis round trip**.
3. The answer is `allowed`, `remaining`, `resetAt`, `retryAfterMs`, `degraded`. A blocked request is still HTTP 200; the SDK turns it into a `429`.
4. If Redis can't answer in 50 ms, the rule's failure policy decides, and the answer is marked `degraded`.
5. Each decision is queued, off the request path, onto a Redis stream; the aggregator turns the stream into the live dashboard.

The four algorithms, with worked examples and the real scripts: **[docs/ALGORITHMS.md](docs/ALGORITHMS.md)**.

## What it looks like

| Live traffic | Rules |
|---|---|
| ![Live traffic](docs/screenshots/dashboard-live.png) | ![Rules](docs/screenshots/dashboard-rules.png) |
| **Rule editor and simulator** (a fixed window lets 20 through a boundary attack against a limit of 10) | **Service keys** (shown once, revocable instantly) |
| ![Rule editor](docs/screenshots/dashboard-rule-editor.png) | ![Keys](docs/screenshots/dashboard-keys.png) |

Dashboard screenshots show the real UI with sample data. More: [login](docs/screenshots/dashboard-login.png), [settings](docs/screenshots/dashboard-settings.png), [Grafana service health](docs/screenshots/grafana-service-health.png), [Grafana rules](docs/screenshots/grafana-rules.png).

---

## Repository layout

A **monorepo** with two ecosystems side by side: TypeScript (pnpm workspaces + Turborepo) and Java (Maven multi-module). `apps/` holds things that run as processes; `packages/` holds libraries; `examples/` proves each SDK end to end.

```text
throttlekit/
│
├── apps/                                   ── things that run as processes
│   │
│   ├── limiter-service/                    The core: decision API, admin API, simulator.  Java 21 · Spring Boot 4.2 · Maven
│   │   ├── Dockerfile                      builds with the Maven wrapper inside the image; runs as a non-root user
│   │   ├── pom.xml
│   │   └── src/
│   │       ├── main/java/dev/throttlekit/limiter/
│   │       │   ├── LimiterApplication.java
│   │       │   ├── algorithm/              the four algorithms (strategy + Lua plumbing)
│   │       │   │   ├── Algorithm.java · RateLimitAlgorithm.java · RateLimitAlgorithms.java
│   │       │   │   ├── LuaRateLimitAlgorithm.java       shared: build key → run script → map the 5 values
│   │       │   │   ├── Fixed/Sliding/Token/LeakyBucket…Algorithm.java   each supplies its 2 parameters
│   │       │   │   ├── EffectiveLimit.java · Decision.java · RedisKeys.java
│   │       │   │   ├── RedisWarmUp.java                 2,000 real script calls before the web server starts
│   │       │   │   └── lua/                             LuaScript (source + SHA) · LuaScriptExecutor (EVALSHA, NOSCRIPT retry)
│   │       │   ├── api/                    REST controllers and DTOs
│   │       │   │   ├── CheckController · RuleController · KeyController
│   │       │   │   ├── CheckRequest/Response · RuleDtos · ApiExceptionHandler
│   │       │   │   └── RequestIdFilter · RequestSizeLimitFilter (64 KiB)
│   │       │   ├── auth/                   service keys: generation, SHA-256, scopes, cache, after-commit revocation
│   │       │   ├── config/                 typed properties · Lettuce setup (50 ms script timeout) · management-port token
│   │       │   ├── decision/               DecisionService (the hot path) · DecisionMetrics
│   │       │   ├── error/                  ApiException · ErrorBody · request ids
│   │       │   ├── events/                 DecisionEvent · DecisionEventPublisher (queue → pipelined XADD)
│   │       │   ├── messaging/              Redis pub/sub: rules.updated, keys.revoked
│   │       │   ├── naive/                  the deliberately WRONG limiter kept as a test exhibit (Phase 1)
│   │       │   ├── resilience/             RedisGuard (circuit breaker + bulkhead) · LocalFallbackLimiter
│   │       │   ├── rules/                  Rule, overrides, validation, cache, service, repository, audit
│   │       │   ├── simulate/               Simulator · traffic shapes (real scripts, synthetic time)
│   │       │   └── warmup/                 StartupWarmUp (HTTP + decision path, before readiness)
│   │       ├── main/resources/
│   │       │   ├── application.yml         every setting, with defaults
│   │       │   ├── lua/                    fixed_window.lua · sliding_window.lua · token_bucket.lua · leaky_bucket.lua
│   │       │   ├── db/migration/           V1__init.sql (4 tables) · V2__audit_rule_name_index.sql
│   │       │   └── META-INF/spring/        registers the management-port token filter
│   │       └── test/                       150 tests: algorithms (+ jqwik properties), API, auth, resilience (chaos), events, simulator
│   │
│   ├── aggregator/                         Turns the decision stream into live statistics.  Node 22 · TypeScript
│   │   ├── src/
│   │   │   ├── index.ts · config.ts · events.ts
│   │   │   ├── consumer/decision-consumer.ts   XREADGROUP + XACK, resumes pending entries, recovers from NOGROUP
│   │   │   ├── stats/stats-store.ts            15-minute ring buffer of per-second rollups, latency histogram
│   │   │   ├── stats/space-saving.ts           bounded-memory "top throttled" sketch
│   │   │   └── http/server.ts                  /stats/* · /stream (SSE) · /metrics · /health (+ optional bearer token)
│   │   └── test/                           22 tests (real Redis through Testcontainers)
│   │
│   └── dashboard/                          The operator UI.  Next.js 16 (App Router) · React 19 · Tailwind 4 · Recharts
│       ├── app/
│       │   ├── page.tsx                    Live view
│       │   ├── rules/ (list, new, [name])  rule list, editor, simulator, audit history
│       │   ├── keys/ · settings/ · login/  keys, connection health, password login (+ attempt limit)
│       │   └── api/…                       server-side route handlers: they hold the ADMIN key, the browser never does
│       ├── components/                     live/live-dashboard · rules/rule-editor, enabled-toggle · keys/keys-manager · nav
│       ├── lib/                            env · session (signed cookie) · upstream (proxy) · login-throttle · format
│       ├── next.config.ts                  security headers
│       └── test/                           8 tests (login throttle)
│
├── packages/                               ── libraries, published or shared
│   ├── contracts/                          THE source of truth for the HTTP API
│   │   ├── openapi.yaml                    OpenAPI 3.1
│   │   └── src/generated/api.ts            generated TypeScript types (committed; CI checks they are current)
│   ├── sdk-node/                           @yourscope/throttlekit-node: Express middleware + framework-free client (undici)
│   │   ├── src/{client,middleware,identity,errors,types,index}.ts
│   │   └── test/                           28 tests against an in-process mock ThrottleKit
│   ├── spring-boot-starter/                throttlekit-spring-boot-starter: @RateLimit, SpEL keys, auto-configuration
│   │   └── src/main/java/dev/throttlekit/spring/   RateLimit · RateLimitAspect · RestThrottleKitClient · ThrottleKitAutoConfiguration · …
│   ├── tsconfig/                           shared TypeScript configs (base, library, node, nextjs)
│   └── eslint-config/                      shared ESLint 9 config
│
├── examples/                               ── each SDK, used for real
│   ├── express-demo/                       a plain Express app protected by one middleware (port 3002)
│   └── spring-demo/                        a Spring Boot app using @RateLimit (port 8082)
│
├── deploy/                                 ── running and measuring it
│   ├── docker-compose.yml                  infra: Redis, Postgres, Prometheus, Grafana, Toxiproxy (all ports on 127.0.0.1)
│   ├── docker-compose.apps.yml             the three apps; used together with the file above (pnpm stack:up)
│   ├── prometheus/                         prometheus.yml (apps on the host) · prometheus.stack.yml (apps in Docker)
│   ├── grafana/                            provisioning + dashboards: service-health.json · rules.json
│   ├── toxiproxy/                          fault-injection proxy in front of Redis (used by the chaos test)
│   ├── k6/                                 load tests: steady · spike · soak · boundary-burst · hot-key · sdk-express · demo-full · demo-mixed
│   ├── bench/                              memory-per-key.sh · reservation.mjs (SDK token-reservation experiment)
│   └── demo/                               seed.sh: creates the demo rules and keys
│
├── docs/                                   ── documentation (see the map below)
│   ├── README.md · PRODUCT.md · ALGORITHMS.md · DEMO.md · HANDOVER.md
│   ├── notes/                              design.md (trade-offs, rejected options) · benchmarks.md (measured numbers)
│   ├── diagrams/ (src/ → *.png)            diagram sources (Mermaid, HTML) and the rendered images
│   ├── screenshots/                        dashboard (sample data) and Grafana screenshots
│   └── ci/                                 the GitHub Actions workflow (written, not yet enabled) and how to enable it
│
├── scripts/
│   ├── mvn.mjs                             cross-platform Maven launcher used by the Java modules' package.json scripts
│   ├── render-diagrams.mjs                 pnpm docs:diagrams → re-renders docs/diagrams/*.png
│   └── algo-compare.mjs                    builds the "same traffic, four algorithms" figure from real simulator runs
│
├── issues/                                 backlog of problems found (currently none open) + the list of what was fixed
├── .changeset/                             Changesets (versioning + changelog of the npm SDK)
├── .mvn/wrapper/ · mvnw · mvnw.cmd         Maven wrapper (pins Maven 3.9.12)
├── pom.xml                                 Maven parent: modules, Java 21, shared versions, build rules
├── package.json · pnpm-workspace.yaml · pnpm-lock.yaml · turbo.json     the TypeScript workspace
├── .env.example                            every environment variable, with its development default
├── .nvmrc (Node 22) · .java-version (21) · .editorconfig · .gitattributes · .dockerignore · .vscode/
└── README.md                               this file
```

## How the parts depend on each other

![How the parts depend on each other](docs/diagrams/module-dependencies.png)

Turborepo drives both ecosystems: each Java module has a tiny `package.json` whose scripts call `scripts/mvn.mjs`, so `pnpm build` and `pnpm test` cover everything. How the two build systems fit together: [PRODUCT.md §8](docs/PRODUCT.md#8-monorepo-layout).

---

## Prerequisites

- **JDK 21** (e.g. Temurin). The build refuses older JDKs. Point `JAVA_HOME` at it.
  - **VS Code:** also point the Java extension at JDK 21, or it compiles with an older JDK and shows errors for Java 21 APIs. In your user settings: `"java.jdt.ls.java.home": "<path to JDK 21>"` and `"java.configuration.runtimes": [{ "name": "JavaSE-21", "path": "<path to JDK 21>", "default": true }]`. Maven always rebuilds the classes from scratch (`-Dmaven.clean.skip=true` skips that), so a class file the IDE wrote can't affect a Maven run.
- **Node.js 22** and **pnpm 11** (`corepack enable`)
- **Docker** (infrastructure, Testcontainers, the full stack)
- Optional: [k6](https://k6.io) for load tests (install below). Maven itself is optional, since the repo ships `mvnw`.

**Installing k6**

```bash
winget install k6 --source winget   # Windows (or: choco install k6)
brew install k6                     # macOS
# Linux: see https://grafana.com/docs/k6/latest/set-up/install-k6/
k6 version                          # verify
```

On Windows, open a **new terminal** after installing, because an already-open one doesn't see the updated `PATH`. In Git
Bash you can instead run `export PATH="$PATH:/c/Program Files/k6"`. No install at all? Use Docker:
`docker run --rm -i --network host -e API_KEY=$(cat deploy/demo/.check-key) grafana/k6 run - < deploy/k6/demo-full.js`
(on Docker Desktop, add `-e BASE_URL=http://host.docker.internal:8080` and drop `--network host`).

## Quick start

**Option A: everything in Docker** (the quickest way to see it):

```bash
pnpm install
pnpm stack:up                       # builds and starts Redis, Postgres, limiter, aggregator, dashboard, Prometheus, Grafana
deploy/demo/seed.sh                 # 5 demo rules + 3 keys
# open http://localhost:3000   (password: admin)
```

If `seed.sh` answers **401**, the limiter has no admin key, usually because it never became ready. Check
`curl http://127.0.0.1:8081/actuator/health/readiness` and `docker logs throttlekit-limiter-1`. After Docker Desktop
restarts, a container can lose its network ("Unable to connect to Redis" in the limiter log); fix it with
`docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.apps.yml up -d --force-recreate redis`
and then `restart limiter`. The admin key is only created when the key table is empty. If the app containers
(limiter, aggregator, dashboard) exit with "network ... not found", recreate them with
`docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.apps.yml up -d --force-recreate limiter aggregator dashboard`.

`seed.sh` is for a fresh database: a second run prints **409** for rules that already exist (harmless). If the database
was reset, run it again, because the key in `deploy/demo/.check-key` is then stale and k6 gets 401s (flat charts).
Load scripts other than `demo-full.js` default to a rule named `public-api-default`; pass `-e RULE_ID=public-api` for the seeded one.

**Option B: develop with hot reload** (infrastructure in Docker, apps on your machine):

```bash
java -version                       # must say 21 (see Prerequisites)
cp .env.example .env                # Windows PowerShell: Copy-Item .env.example .env
pnpm install
pnpm infra:up                       # Redis, Postgres, Prometheus, Grafana, Toxiproxy
pnpm dev                            # limiter + aggregator + dashboard, all with reload
```

`pnpm dev` starts the three apps in one terminal. The first limiter start takes about 20 s (Maven compiles). Wait for
the `Started ... in N seconds` log line, then:

```bash
curl http://127.0.0.1:8081/actuator/health      # {"status":"UP"}
deploy/demo/seed.sh                             # 5 demo rules + 3 keys (Git Bash / macOS / Linux; on Windows use Git Bash)
# open http://localhost:3000   (password: admin, from .env)
```

All three apps read the repo-root `.env` (variables already set in your shell win), so `TK_BOOTSTRAP_ADMIN_KEY`
creates the admin key on the **first start against an empty database**. If you already started the limiter without
it, run `pnpm infra:down` (wipes the volumes) and start again.

Or run the apps in three terminals: `pnpm --filter @throttlekit/limiter-service dev`,
`pnpm --filter @throttlekit/aggregator dev`, `pnpm --filter @throttlekit/dashboard dev`.

Run the limiter against throwaway containers, without `infra:up`:

```bash
./mvnw -pl apps/limiter-service spring-boot:test-run
```

**First request**

```bash
# on first start the limiter creates an ADMIN key from TK_BOOTSTRAP_ADMIN_KEY (the Docker stack sets it; option B reads it from `.env`)
curl -X POST localhost:8080/v1/rules -H "Authorization: Bearer tk_dev_admin_change_me" -H "Content-Type: application/json" \
  -d '{"name":"demo","algorithm":"SLIDING_WINDOW","limitCount":5,"windowSeconds":60,"failureMode":"FAIL_OPEN"}'
curl -X POST localhost:8080/v1/keys -H "Authorization: Bearer tk_dev_admin_change_me" -H "Content-Type: application/json" \
  -d '{"name":"my-app","scope":"CHECK"}'                      # copy "key" from the answer: shown once
for i in 1 2 3 4 5 6; do curl -s -X POST localhost:8080/v1/check -H "Authorization: Bearer <that key>" \
  -H "Content-Type: application/json" -d '{"ruleId":"demo","identity":"alice"}'; echo; done   # the 6th is "allowed": false
```

## Everyday commands

| Task | Command |
|---|---|
| Build everything (TS + Java) | `pnpm build` |
| Test everything | `pnpm test` |
| Lint / typecheck TS | `pnpm lint` / `pnpm typecheck` |
| Java only | `./mvnw verify` |
| One Java module | `./mvnw -pl apps/limiter-service -am verify` |
| One TS package | `pnpm --filter @yourscope/throttlekit-node test` |
| Run all dev servers | `pnpm dev` |
| Regenerate API types | `pnpm contracts:gen` |
| Re-render doc diagrams | `pnpm docs:diagrams` |
| Infra up / down (down wipes volumes) / logs | `pnpm infra:up` / `pnpm infra:down` / `pnpm infra:logs` |
| Full stack in Docker | `pnpm stack:up` / `pnpm stack:down` |
| Seed demo data | `deploy/demo/seed.sh` |
| Load tests | `k6 run deploy/k6/steady.js` (also `spike`, `soak`, `boundary-burst`, `hot-key`, `sdk-express`, `demo-full`) |
| Memory per million keys | `N=1000000 deploy/bench/memory-per-key.sh` |
| Version / publish the Node SDK | `pnpm changeset` / `pnpm release` |

## Local URLs and ports

Every port in the bundled Compose files is bound to `127.0.0.1`.

| Service | URL |
|---|---|
| Dashboard | http://localhost:3000 (stack password: `admin`) |
| Limiter API | http://localhost:8080 |
| Limiter health / metrics | http://localhost:8081/actuator/health · `/actuator/prometheus` |
| Aggregator | http://localhost:8090/health |
| Grafana | http://localhost:3001 (anonymous viewer; admin/admin to edit) |
| Prometheus | http://localhost:9090 |
| Redis / PostgreSQL | 6379 / 5432 |
| Toxiproxy API / Redis proxy | 8474 / 26379 |
| Express demo / Spring demo | 3002 / 8082 |

## Configuration

Every setting has a development default; the full list is in [docs/PRODUCT.md §17](docs/PRODUCT.md#17-configuration-reference) and `.env.example`. The ones to change before real use are in [docs/HANDOVER.md §5.3](docs/HANDOVER.md#53-production-configuration-change-all-of-these).

## Testing

| Where | What | How |
|---|---|---|
| `apps/limiter-service` | **150 tests**: Lua algorithms on real Redis, jqwik property tests (thousands of random timelines, including clock steps backwards), the race proof (naive limiter vs Lua), API tests on real Postgres + Redis, chaos tests that stop Redis behind Toxiproxy | `./mvnw -pl apps/limiter-service verify` |
| `packages/spring-boot-starter` | 23 tests: SpEL keys, 429/503 mapping, fail-closed, auto-configuration | `./mvnw -pl packages/spring-boot-starter verify` |
| `packages/sdk-node` | 28 Vitest tests | `pnpm --filter @yourscope/throttlekit-node test` |
| `apps/aggregator` | 22 tests, including a real Redis consumer | `pnpm --filter @throttlekit/aggregator test` |
| `apps/dashboard` | 8 tests (login throttle) | `pnpm --filter @throttlekit/dashboard test` |

Strategy and the full list: [docs/PRODUCT.md §19](docs/PRODUCT.md#19-testing-strategy).

## Documentation map

| Document | For | What it covers |
|---|---|---|
| **[docs/DEMO.md](docs/DEMO.md)** | Presenters, clients | The application explained in plain language, a 20-minute demo script with screenshots, answers to client questions |
| **[docs/HANDOVER.md](docs/HANDOVER.md)** | Whoever hands it over, and the client's engineering/ops team | Deliverables, deployment, production configuration, monitoring and alerts, a runbook, integration, security, known limits, acceptance checklist |
| **[docs/PRODUCT.md](docs/PRODUCT.md)** | Everyone building or operating it | The complete product and technical reference: architecture, data model, API, SDKs, dashboard, failure handling, security, observability, configuration, testing, roadmap, decisions |
| **[docs/ALGORITHMS.md](docs/ALGORITHMS.md)** | Engineers, technical clients | The four algorithms in depth: how each decides, worked examples, the real scripts, time handling, memory, tests |
| **[docs/notes/benchmarks.md](docs/notes/benchmarks.md)** | Engineers, sizing | Measured throughput, latency, failure behaviour, memory; method and caveats; what is not measured yet |
| **[docs/notes/design.md](docs/notes/design.md)** | Engineers | Why things are the way they are: trade-offs, rejected options, decisions |
| [docs/README.md](docs/README.md) | Doc authors | How the docs are organised, and how to regenerate diagrams |
| [issues/README.md](issues/README.md) | Maintainers | Backlog process and the list of problems already fixed |
