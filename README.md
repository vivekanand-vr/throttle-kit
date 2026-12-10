# ThrottleKit

**Distributed rate limiting as a service.** Self-hosted, configured from a dashboard, used through a one-line middleware.

- Atomic, race-free limits in Redis (Lua): fixed window, sliding window, token bucket, leaky bucket
- Rules managed at runtime (Postgres), propagated to every node in under a second
- Per-rule fail-open / fail-closed policy with a local fallback limiter
- Live dashboard (Next.js), Prometheus + Grafana
- Node SDK (Express middleware) and Spring Boot starter (`@RateLimit`)

> **Status:** Phase 6 done: the Spring Boot starter protects a separate app with one dependency and one `@RateLimit`, verified against the real service (and the Node SDK from Phase 5 behaves the same). Next: Phase 7, metrics pipeline and dashboard. See the roadmap in [docs/PRODUCT.md §20](docs/PRODUCT.md#20-build-roadmap).

![ThrottleKit system overview](docs/diagrams/architecture.png)

## How it works

Every check is one atomic Lua script in Redis, so limits hold across any number of app servers:

![Request lifecycle of POST /v1/check](docs/diagrams/request-lifecycle.png)

Rules are edited live from the dashboard, with a simulator to preview a rule before saving it:

![Dashboard live view](docs/diagrams/dashboard-live.png)

More diagrams (algorithms, failure handling, rule propagation) are in [docs/PRODUCT.md](docs/PRODUCT.md).

## Repository layout

| Path | What | Stack |
|---|---|---|
| [apps/limiter-service](apps/limiter-service) | Decision API, rule/key admin API, simulator | Spring Boot 3.5, Java 21, Maven |
| [apps/aggregator](apps/aggregator) | Consumes decision stream, serves stats + SSE | Node.js, TypeScript |
| [apps/dashboard](apps/dashboard) | Rules, keys, live traffic UI | Next.js 16, React 19, Tailwind 4 |
| [packages/contracts](packages/contracts) | OpenAPI spec + generated TS types | OpenAPI 3.1 |
| [packages/sdk-node](packages/sdk-node) | `@yourscope/throttlekit-node` | TypeScript, undici, tsup |
| [packages/spring-boot-starter](packages/spring-boot-starter) | `@RateLimit` + auto-config | Spring Boot, Maven |
| [packages/tsconfig](packages/tsconfig), [packages/eslint-config](packages/eslint-config) | Shared TS/lint config | |
| [examples/](examples) | Express and Spring demo apps | |
| [deploy/](deploy) | Docker Compose, Prometheus, Grafana, Toxiproxy, k6 | |
| [docs/](docs) | Product doc, design notes, benchmarks, ADRs | |

## Prerequisites

- **JDK 21** (e.g. Temurin). The build refuses older JDKs. Point `JAVA_HOME` at it.
- **Node.js 22** and **pnpm 11** (`corepack enable`)
- **Docker** (infra + Testcontainers)
- Optional: [k6](https://k6.io) for load tests. Maven itself is optional, since the repo ships `mvnw`.

## Quick start

```bash
cp .env.example .env
pnpm install
pnpm infra:up                       # Redis, Postgres, Prometheus, Grafana, Toxiproxy

./mvnw -pl apps/limiter-service spring-boot:run     # Windows: mvnw.cmd ...
pnpm --filter @throttlekit/aggregator dev
pnpm --filter @throttlekit/dashboard dev            # http://localhost:3000
```

Run the limiter against throwaway containers, without `infra:up`:

```bash
./mvnw -pl apps/limiter-service spring-boot:test-run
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
| Regenerate API types | `pnpm contracts:gen` |
| Re-render doc diagrams | `pnpm docs:diagrams` |
| Full stack in Docker | `pnpm stack:up` / `pnpm stack:down` |
| Stop infra (and wipe volumes) | `pnpm infra:down` |
| Load test | `k6 run deploy/k6/steady.js` |

## Local URLs

| Service | URL |
|---|---|
| Dashboard | http://localhost:3000 |
| Limiter API | http://localhost:8080 |
| Limiter health / metrics | http://localhost:8081/actuator/health, `/actuator/prometheus` |
| Aggregator | http://localhost:8090/health |
| Grafana (admin/admin) | http://localhost:3001 |
| Prometheus | http://localhost:9090 |

## Documentation

- [docs/PRODUCT.md](docs/PRODUCT.md): what ThrottleKit is, its architecture, algorithms, API and roadmap
- [docs/design.md](docs/design.md): trade-offs and rejected options
- [docs/benchmarks.md](docs/benchmarks.md): measured numbers
- [docs/adr/](docs/adr): architecture decision records
- [docs/diagrams/](docs/diagrams): diagram sources and how to re-render them
