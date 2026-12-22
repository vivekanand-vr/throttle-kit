# ThrottleKit — Handover guide

> What to hand to a client, how they deploy and run it, what to watch, what to do when something breaks, and what they should know before they depend on it.
> Written for two readers: **you**, preparing the handover, and **the client's engineering and operations team**, receiving it.

**Contents**
1. [What is being handed over](#1-what-is-being-handed-over)
2. [Before you hand it over: decisions and clean-up](#2-before-you-hand-it-over-decisions-and-clean-up)
3. [The system on one page](#3-the-system-on-one-page)
4. [Requirements and sizing](#4-requirements-and-sizing)
5. [Deploying](#5-deploying)
6. [First day: from install to a protected endpoint](#6-first-day-from-install-to-a-protected-endpoint)
7. [Running it: monitoring and routine tasks](#7-running-it-monitoring-and-routine-tasks)
8. [Runbook: when something is wrong](#8-runbook-when-something-is-wrong)
9. [Integrating applications](#9-integrating-applications)
10. [Security notes](#10-security-notes)
11. [Known limitations](#11-known-limitations)
12. [Working on the code](#12-working-on-the-code)
13. [Knowledge-transfer plan](#13-knowledge-transfer-plan)
14. [Acceptance checklist](#14-acceptance-checklist)

---

## 1. What is being handed over

![What you receive](diagrams/deliverables.png)

| Deliverable | Where | Notes |
|---|---|---|
| **Source code** (Java + TypeScript monorepo) | this repository | Full history in git |
| **Limiter service** | image from `apps/limiter-service/Dockerfile` | Spring Boot 4.2, Java 21. The decision API, admin API and simulator |
| **Aggregator** | image from `apps/aggregator/Dockerfile` | Node 22. Live statistics |
| **Dashboard** | image from `apps/dashboard/Dockerfile` | Next.js 16. Rules, keys, live traffic |
| **Node SDK** | `packages/sdk-node` | Express middleware + client. Package name is a placeholder (`@yourscope/throttlekit-node`, see §2) |
| **Spring Boot starter** | `packages/spring-boot-starter` | `@RateLimit` annotation. Maven coordinates `dev.throttlekit:throttlekit-spring-boot-starter` |
| **API contract** | `packages/contracts/openapi.yaml` | The single source of truth for the HTTP API |
| **Deployment files** | `deploy/` | Docker Compose (infra + apps), Prometheus, Grafana dashboards, Toxiproxy, k6 load tests, demo seed |
| **Tests** | `*/src/test`, `*/test` | 150 limiter tests, 23 starter, 28 SDK, 22 aggregator, 8 dashboard |
| **Documentation** | `docs/`, `README.md` | See the reading order in §13 |

---

## 2. Before you hand it over: decisions and clean-up

These are things only **you** can decide, and a client will ask about each one. Settle them first.

| # | Decision | Why it matters | Where |
|---|---|---|---|
| 1 | **License.** There is **no LICENSE file** in the repository root, although the SDK's `package.json` says `MIT`. | Without a license the client has no clear right to use or change the code. Choose one (or an assignment of rights in the contract) and add it. | repo root, `packages/sdk-node/package.json` |
| 2 | **npm scope.** The SDK is named `@yourscope/throttlekit-node`, a placeholder. | Pick the client's real scope (or yours) before publishing. Search and replace `@yourscope` across `packages/`, `examples/`, `docs/`. | `packages/sdk-node/package.json` and imports |
| 3 | **Maven coordinates.** The Java group id is `dev.throttlekit`. | Keep it, or rename to the client's reverse domain (`pom.xml`, package names `dev.throttlekit.*`). Renaming packages is mechanical but touches many files. | all `pom.xml`, Java packages |
| 4 | **Where do the artifacts live?** | The Docker images and the SDK/starter packages have not been published anywhere. The client needs a registry (GHCR, ECR, Docker Hub; npm; Maven repository) and CI to build into it. | see §12 (CI is written but not committed) |
| 5 | **Secrets and the git history.** | The history must not contain real secrets. The repo only holds dev defaults (`tk_dev_admin_change_me`, `admin`). Check that no remote URL, config file or commit contains a token or password (`git remote -v`, `git log -p -S<secret>`), and revoke any that does. | `git remote -v`, history |
| 6 | **Who supports it afterwards?** | See §13 and §11. Agree what you support and for how long. | contract |
| 7 | **Support for Spring Boot / Node versions.** | Boot 4.2 and Node 22 are current today; the client's patching policy decides who bumps them. | [design.md](notes/design.md#spring-boot-42) |

Clean-up checklist for the repository you hand over:

- [ ] `git status` is clean, `main` is the delivery branch, history is the history you want them to have
- [ ] `docs/` reads correctly (the status line in `docs/PRODUCT.md` and the root `README.md`)
- [ ] All tests pass on a clean checkout: `pnpm install && pnpm test` (TypeScript) and `JAVA_HOME=<jdk21> ./mvnw verify` (Java; needs Docker for Testcontainers)
- [ ] `docker compose … build` builds all three images (done in Phase 8, repeat it on the delivery commit)
- [ ] A fresh `pnpm stack:up` + `deploy/demo/seed.sh` + the demo in [DEMO.md](DEMO.md) works from scratch

---

## 3. The system on one page

![Architecture](diagrams/architecture.png)

**Two planes.** The *data plane* (`POST /v1/check`) is hot, in memory plus one Redis round trip, and never waits on Postgres. The *control plane* (rules, keys, audit) is low-volume and durable, in Postgres. If Postgres is down, checks keep working from cached rules.

![What runs where](diagrams/deployment.png)

| Component | Port | Depends on | If it is down |
|---|---|---|---|
| **Limiter** (one or more nodes) | 8080 API, 8081 management | Redis, Postgres | Apps use their SDK's `onError` policy. Run ≥ 2 nodes |
| **Redis 7** | 6379 | – | Checks use each rule's failure policy; counters are lost (they are short-lived by design) |
| **PostgreSQL 16** | 5432 | – | Can't edit rules or keys; checks continue from cached rules and keys |
| **Aggregator** | 8090 | Redis | Dashboard's live view goes blank; **decisions are unaffected** |
| **Dashboard** | 3000 | Limiter, Aggregator | Operators lose the UI; the API and the apps are unaffected |
| **Prometheus / Grafana** | 9090 / 3001 | – | Metrics are not collected; nothing else changes |

**State.** Counters in Redis are ephemeral on purpose (each has a TTL of about two windows), so Redis needs **no backups and no persistence**. Postgres holds the only durable data: rules, overrides, keys (hashed) and the audit log.

More depth: [PRODUCT.md §6](PRODUCT.md#6-architecture) and [ALGORITHMS.md](ALGORITHMS.md).

---

## 4. Requirements and sizing

### Software

| | |
|---|---|
| To **run** | Docker (or any container runtime), Redis 7, PostgreSQL 16 |
| To **build** | JDK 21 (the build refuses older), Node 22 + pnpm 11, Docker |
| Browser for the dashboard | Any current browser |

### Starting sizes (measured, then rounded up: [benchmarks.md](notes/benchmarks.md))

| Component | Starting point | Why |
|---|---|---|
| Limiter node | 2 vCPU, 1 GB RAM | ~10,000 checks/s per node on a laptop with everything shared; the JVM used ~14% CPU. Container flag `-XX:MaxRAMPercentage=75` is set |
| Redis | 1 vCPU, **200 bytes × active identities** + headroom (1M active identities ≈ 0.2 GB; leave 2×) | Measured 171–240 MB per million keys. Set `maxmemory` and `maxmemory-policy volatile-ttl` |
| PostgreSQL | smallest tier | A handful of small tables; rule reads are cached |
| Aggregator | 256 MB | Keeps the last 15 minutes of per-second totals in memory (bounded) |
| Dashboard | 256 MB | |

**Scaling.** To handle more checks, add limiter nodes (they are stateless) behind a load balancer; all state is shared through Redis and Postgres. The practical ceiling is then **one Redis instance** (Cluster support is designed in, via hash tags, but untested: see §11). Set `TK_NODE_COUNT` to the number of limiter nodes: the failure-policy fallback divides each limit by it.

### Network

- Apps → limiter: HTTPS (terminate TLS at your proxy or ingress). Keep latency low: the SDK times out at 50 ms by default.
- Limiter → Redis and Postgres, and aggregator → Redis: private network.
- Keep **8081** (management), **8090** (aggregator), Redis and Postgres off the public network.

---

## 5. Deploying

### 5.1 Build the images

From the repository root (the Dockerfiles use the root as the build context):

```bash
docker build -f apps/limiter-service/Dockerfile -t <registry>/throttlekit-limiter:<version> .
docker build -f apps/aggregator/Dockerfile      -t <registry>/throttlekit-aggregator:<version> .
docker build -f apps/dashboard/Dockerfile       -t <registry>/throttlekit-dashboard:<version> .
```

Build the three one after another on a developer laptop (Docker Desktop's network can drop connections when three builds download at once; the pnpm download is retried five times in the Node images).

### 5.2 Run

**Smallest real deployment: one host with Docker Compose.** `deploy/docker-compose.yml` (Redis, Postgres, Prometheus, Grafana, Toxiproxy) plus `deploy/docker-compose.apps.yml` (limiter, aggregator, dashboard) is the whole system; `pnpm stack:up` runs both. **Those files are written for development**: every secret is a default and Postgres has a fixed password. Copy them and change what §5.3 lists before using them anywhere real.

**Kubernetes or another orchestrator.** There is no Helm chart yet (§11). Each component is a plain container with health probes, so a manifest per component is straightforward:

| Component | Liveness | Readiness |
|---|---|---|
| Limiter | `GET :8081/actuator/health/liveness` | `GET :8081/actuator/health/readiness` (turns UP only after warm-up, so a cold node gets no traffic) |
| Aggregator | `GET :8090/health` | same |
| Dashboard | `GET :3000/api/health` is a *dependency* check: use a TCP probe on 3000 | |

Run **two or more limiter nodes**. Give them a rolling-update strategy with `maxUnavailable: 0`: new nodes join only when ready.

### 5.3 Production configuration: change all of these

![Who holds which secret](diagrams/security-boundaries.png)

| Setting | Component | Dev default | Production |
|---|---|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | limiter | `…localhost…/throttlekit`, `throttlekit` / `throttlekit` | Your Postgres and a strong password. The user needs DDL rights on first start (Flyway creates the tables) |
| `REDIS_URL` | limiter, aggregator | `redis://localhost:6379` | Your Redis. Passwords and TLS go in the URL (`redis://:pass@host:6379`, `rediss://…`). **Not exercised by the test suite: test before relying on it** |
| `TK_BOOTSTRAP_ADMIN_KEY` | limiter | `tk_dev_admin_change_me` | A long random value (≥ 16 characters) **only for the first start**; create real keys, then **revoke it** and remove the variable (§6) |
| `TK_MANAGEMENT_TOKEN` | limiter | empty (open) | A random token; give the same value to Prometheus (`authorization.credentials`). `/actuator/health` stays open for probes |
| `TK_NODE_COUNT` | limiter | `1` | Number of limiter nodes |
| `TK_NODE_ID` | limiter | hostname | Optional: a stable id per node (shown in decision events) |
| `AGGREGATOR_TOKEN` | aggregator **and** dashboard | empty (open) | The same random value in both |
| `CONSUMER_NAME` | aggregator | hostname | Keep stable per instance (a restarted aggregator re-reads its own pending events) |
| `TK_ADMIN_KEY` | dashboard | `tk_dev_admin_change_me` | An **ADMIN-scope** key you created in §6 |
| `DASHBOARD_PASSWORD` | dashboard | `admin` (compose) / empty (open!) | A strong password. **Empty means no login at all** |
| `SESSION_SECRET` | dashboard | placeholder | ≥ 16 random characters; signs the session cookie |
| `SESSION_COOKIE_SECURE` | dashboard | `false` | `true` once the dashboard is served over HTTPS |
| `LIMITER_URL`, `LIMITER_MANAGEMENT_URL`, `AGGREGATOR_URL`, `GRAFANA_URL` | dashboard | localhost | Internal addresses |
| Grafana `GF_SECURITY_ADMIN_PASSWORD`, anonymous access | Grafana | `admin`, anonymous Viewer **on** | Change the password; turn anonymous access off unless you want it |
| Compose `ports:` | all | `127.0.0.1:…` | Publish only what must be reachable (the limiter API behind TLS, the dashboard); never Redis, Postgres, 8081 or 8090 |

Every property, with defaults: [PRODUCT.md §17](PRODUCT.md#17-configuration-reference).

### 5.4 Redis settings

```text
redis-server --maxmemory <size> --maxmemory-policy volatile-ttl --appendonly no
```

`volatile-ttl` evicts the keys closest to expiry first (every counter has a TTL), so a full Redis sheds the least useful data first. No persistence is needed.

### 5.5 Upgrades

- **Rolling restart** of limiter nodes is safe: the database schema is migrated by Flyway on start-up (migrations are additive, `V1`, `V2`, …), and a new node serves traffic only after warm-up.
- **Take care when a release changes the Redis key format.** (One did: since Phase 8 keys use the rule's UUID, so the first deploy of that version started every counter fresh; old keys simply expired.) Release notes should say so.
- Upgrade the **dashboard and aggregator** independently; the HTTP contract is `packages/contracts/openapi.yaml`.

---

## 6. First day: from install to a protected endpoint

1. **Start** the stack with the production configuration of §5.3, with `TK_BOOTSTRAP_ADMIN_KEY` set to a one-time value.
2. **Verify**: `GET /actuator/health/readiness` on 8081 is `UP`; the dashboard's four status dots are green.
3. **Create real keys** (dashboard → Keys, or the API):
   - one **ADMIN** key for the dashboard server (`TK_ADMIN_KEY`),
   - one **CHECK** key **per calling application** (so you can revoke one app without touching the others).
   The full key is shown **once**. Store it in your secret manager.
4. **Revoke the bootstrap key** and remove `TK_BOOTSTRAP_ADMIN_KEY`; restart the dashboard with the new `TK_ADMIN_KEY`.
5. **Create the first rule** (dashboard → Rules → New). Choose the algorithm ([ALGORITHMS.md §3](ALGORITHMS.md#3-choosing-an-algorithm); *sliding window* if unsure), the limit, and the failure mode:
   - **fail-open** for things that must keep working (public API),
   - **fail-closed** for things that must not be abused unprotected (login, payments).
   Use the **simulator** on the rule page to check the behaviour before saving.
6. **Integrate one application** (§9) in staging, with `onError: "fail-open"` first.
7. **Look at the Live view** while you send test traffic; confirm the identity you chose appears in "top throttled" when you exceed the limit.
8. **Load-test** (§7.4) before real traffic.

---

## 7. Running it: monitoring and routine tasks

![What a limiter node does before it takes traffic](diagrams/startup-readiness.png)

### 7.1 What to monitor

Prometheus scrapes the limiter (`:8081/actuator/prometheus`) and the aggregator (`:8090/metrics`); two Grafana dashboards are provisioned (*Service health* and *Rules*).

![Grafana: service health](screenshots/grafana-service-health.png)

Suggested alerts (PromQL; adjust thresholds to the client's traffic):

| Alert | Expression | Meaning / first action |
|---|---|---|
| Limiter down | `up{job="limiter-service"} == 0` for 1 m | A node stopped answering; check the container |
| **Redis circuit open** | `resilience4j_circuitbreaker_state{name="redis",state="open"} == 1` for 1 m | Redis is failing; every decision is degraded. Go to §8 |
| Many degraded decisions | `sum(rate(throttlekit_decisions_total{degraded="true"}[5m])) / sum(rate(throttlekit_decisions_total[5m])) > 0.01` | More than 1% of answers came from the failure policy: Redis trouble or node overload |
| Redis errors | `sum(rate(throttlekit_redis_errors_total[5m])) > 0` (by `reason`: `timeout`, `error`, `circuit_open`, `bulkhead_full`) | `bulkhead_full` = the node is overloaded: add nodes |
| Slow decisions | `histogram_quantile(0.99, sum by (le) (rate(throttlekit_decision_seconds_bucket[5m]))) > 0.05` | p99 above 50 ms (the SDK's timeout) |
| Analytics events dropped | `rate(throttlekit_decision_events_dropped_total[5m]) > 0` | Live view loses data; decisions are fine |
| Aggregator behind | `throttlekit_aggregator_lag_entries > 10000` | Aggregator is slow or stopped |
| Aggregator disconnected | `throttlekit_aggregator_connected == 0` | Aggregator can't reach Redis |

### 7.2 Logs

Plain Spring log lines to standard output (no structured JSON). Worth searching for:

- `Redis circuit State transition …`: every circuit change, with the failure rate that caused it
- `Redis circuit closed again`
- `Could not write … decision events`: analytics trouble (rate-limited to one line per 10 s)
- `Start-up warm-up: …`, `Redis warm-up: …`: a node starting
- `Created bootstrap ADMIN key`: first start

Individual decisions are **not** logged (that is the event stream's job).

### 7.3 Routine tasks

| Task | How |
|---|---|
| Add or change a limit | Dashboard → Rules. Live within ~1 s on every node; versioned; audited |
| Special treatment for a customer or plan | Overrides on the rule: `key:<identity>` or `tier:<name>` |
| Switch a rule off temporarily | Toggle on the Rules list. Checks answer `409 rule_disabled`, which the SDKs treat as *allow* |
| Add a calling application | Dashboard → Keys → new CHECK key (shown once) |
| **Rotate a key** | Create the new key, deploy it to the app, then revoke the old one: revocation reaches every node at once |
| Who changed what? | A rule's page → History (last 20), or `GET /v1/audit?ruleId=<name>` |
| Back up | **PostgreSQL only** (`pg_dump`): rules, overrides, key hashes, audit log. Redis needs no backup |
| Restore | Restore Postgres, restart the limiters. Counters start from zero (a few windows of leniency) |
| Scale out | Add limiter nodes; update `TK_NODE_COUNT` on all of them |

### 7.4 Load-test before go-live

```bash
k6 run -e BASE_URL=https://<limiter> -e API_KEY=<CHECK key> -e RULE_ID=<rule> -e RATE=<expected peak> -e DURATION=5m deploy/k6/steady.js
```

`steady.js` fails if p99 ≥ 10 ms, more than 0.1% of requests fail, or more than 0.1% of decisions are `degraded`. Also run `spike.js` to see overload behaviour. Interpreting results: [benchmarks.md §13](notes/benchmarks.md#13-how-to-reproduce).

---

## 8. Runbook: when something is wrong

| Symptom | Likely cause | What to do |
|---|---|---|
| Apps get **401** from `/v1/check` | Unknown, revoked or mistyped CHECK key | Dashboard → Keys: is the key active? Is the app using the full key (shown once at creation)? |
| Apps get **404 `rule_not_found`** | Wrong `ruleId`, or the rule was deleted | Rules list; the `ruleId` is the rule's *name* |
| Apps get **409 `rule_disabled`** | The rule is switched off | Enable it, or leave it: the SDKs treat this as allow |
| Apps get **400 `cost_exceeds_limit`** | The app asks for more units than the rule's limit (or burst) | Raise the limit, or lower `cost`: this request could never be admitted |
| Apps get **403** | An admin endpoint called with a CHECK key | Use an ADMIN key |
| **Decisions have `degraded: true`** | Redis is unreachable or slow, or the node is overloaded | Check the Redis status / circuit alert; see the next rows |
| **Redis down** | Container or network | Restore Redis. The system recovers by itself within about 5 s. Meanwhile fail-open rules are limited locally, fail-closed rules block |
| **Circuit stays open** after Redis is back | Redis is back but slow, or still failing under load | Check Redis latency (`redis-cli --latency`), memory (`INFO memory`) and `throttlekit_redis_seconds` p99 |
| Many `bulkhead_full` errors, circuit closed | **This node is overloaded** (not a Redis fault) | Add limiter nodes, or check for a traffic spike in the Live view |
| **High latency**, no errors | Redis far away, CPU starved, GC | Check network latency to Redis, node CPU; Grafana *Decision latency* |
| Dashboard: "Could not load rules" | Wrong `TK_ADMIN_KEY`, or the limiter is down | `curl <limiter>:8081/actuator/health/readiness`; check the key's scope is ADMIN |
| Dashboard Live view empty, status dots green | No traffic, or the aggregator lags | `throttlekit_aggregator_lag_entries`; restart the aggregator (it resumes where it stopped) |
| Aggregator status red | Aggregator down or can't reach Redis | Its logs; `AGGREGATOR_URL`/`AGGREGATOR_TOKEN` mismatch between dashboard and aggregator gives 401 |
| Can't log in to the dashboard | Wrong password, or **locked out**: 5 failures per client (30 in total) per 15 minutes | Wait, or restart the dashboard (the counter is in memory) |
| A rule change did not take effect everywhere | Pub/sub message missed | Every node also refreshes every rule in the background each 60 s; check `throttlekit_rule_cache_reloads_total` |
| Postgres down | | Checks continue; rule/key edits fail with 503. Restore Postgres |
| After a limiter restart, the first requests were slow | Warm-up not finished | Make your load balancer use `/actuator/health/readiness` |
| Prometheus shows the limiter target `down` | `TK_MANAGEMENT_TOKEN` set but Prometheus has no matching credentials | Add `authorization: credentials:` to the scrape job |

---

## 9. Integrating applications

### 9.1 Choose

- **Identity**: who is being limited? An API key, a user id, an IP. Pick the most specific stable value. Don't use something an attacker controls freely (a random header).
- **Rule**: one rule per kind of endpoint (`login`, `public-api`, `uploads`), not one per route.
- **`onError`** (what the *app* does if ThrottleKit is unreachable): `fail-open` for most things; `fail-closed` for sensitive endpoints.
- **Cost**: 1 per request, or more for expensive operations.

### 9.2 Node (Express)

```ts
import { throttle } from "@yourscope/throttlekit-node";   // your real package scope

app.use(throttle({
  baseUrl: process.env.THROTTLEKIT_URL!,
  apiKey: process.env.THROTTLEKIT_KEY!,            // a CHECK key
  ruleId: "public-api",
  identify: (req) => req.header("x-api-key") ?? req.ip,
  onError: "fail-open",
  skip: (req) => req.path === "/health",
}));
```

Behind a proxy, set Express' `trust proxy`, or `req.ip` will be the proxy's address. Details and every option: [PRODUCT.md §12.2](PRODUCT.md#122-node-sdk--yourscopethrottlekit-node) and `packages/sdk-node/README.md`.

### 9.3 Spring Boot

```xml
<dependency>
  <groupId>dev.throttlekit</groupId>
  <artifactId>throttlekit-spring-boot-starter</artifactId>
  <version>0.1.0-SNAPSHOT</version>
</dependency>
```

```yaml
throttlekit:
  base-url: https://ratelimit.internal
  api-key: ${THROTTLEKIT_KEY}        # required; startup fails without it
  on-error: fail-open
```

```java
@RateLimit(rule = "payments-strict", key = "#request.getHeader('X-Api-Key')")
@PostMapping("/payments")
public Payment pay(@RequestBody PaymentRequest body) { ... }
```

Details: [PRODUCT.md §12.3](PRODUCT.md#123-spring-boot-starter--throttlekit-spring-boot-starter).

### 9.4 Anything else

`POST /v1/check` with a CHECK key: [PRODUCT.md §11](PRODUCT.md#11-api-reference) and `packages/contracts/openapi.yaml`. A blocked request is still HTTP 200 with `"allowed": false`; **your code** turns that into a 429. A non-200 means ThrottleKit itself had a problem.

### 9.5 Rollout advice

1. Staging, `fail-open`, a generous limit. Watch *top throttled*.
2. Production in **shadow mode**: a very high limit for a week, to learn real traffic.
3. Tighten the limit to the intended value, using the simulator to preview.
4. Move sensitive endpoints to `fail-closed` once you trust the deployment.

---

## 10. Security notes

| Topic | State |
|---|---|
| **Keys** | `tk_live_` + 43 random characters (~256 bits), stored only as SHA-256, shown once, revocable instantly on all nodes (revocation is announced only *after* the database commit) |
| **Scopes** | `CHECK` (decisions only) and `ADMIN` (everything else); an ADMIN key also passes CHECK |
| **Dashboard** | The admin key never reaches the browser; HttpOnly, SameSite=Strict, HMAC-signed 12-hour session; login limited to 5 failures per client and 30 in total per 15 min; frame/sniff/referrer headers |
| **Input** | Identity charset/length, `cost` range and ≤ limit, rule limits, unknown JSON fields rejected, request bodies > 64 KiB get 413 |
| **Internal ports** | Management (8081) and aggregator (8090) support bearer tokens but are **open by default**: keep them on a private network; the bundled Compose files bind everything to 127.0.0.1 |
| **Transport** | Plain HTTP inside the stack. **Terminate TLS at your proxy/ingress** |
| **Redis/Postgres** | Redis has no password in the dev setup; set one (via `REDIS_URL`) and keep it private |
| **Audit** | Every rule change is recorded (who = the *name of the key* that made it, what, before/after) |

Full list: [PRODUCT.md §15](PRODUCT.md#15-security). Before go-live, review it against the client's own policies, and have the client's security team test the deployment.

---

## 11. Known limitations

Be upfront about these with the client. None is a hidden defect: each is documented and has a plan.

| Limitation | Impact | Plan |
|---|---|---|
| **Single Redis instance** | One Redis is the throughput and availability ceiling. Redis Cluster support is designed in (hash tags) but untested | Test on Cluster (PRODUCT.md §23) |
| **No SSO / user accounts** | One shared dashboard password; the audit log records key names, not people | OIDC (future work) |
| **No Helm chart / Kubernetes manifests** | The client writes manifests (§5.2) | Helm chart (future work) |
| **CI is written but not committed** | `docs/ci/ci.yml` runs the Java, Node, contracts and Docker jobs; pushing it needs a token with the `workflow` scope | Move it to `.github/workflows/` (§12) |
| **Login throttle is per instance** | With several dashboard instances, each counts separately | Run one dashboard instance, or add a shared counter |
| **Management/aggregator open by default** | Must be kept on a private network or given tokens | NetworkPolicies when manifests exist |
| **Benchmarks are from one laptop** | Production numbers will differ ([benchmarks.md §11–12](notes/benchmarks.md#11-what-limits-the-numbers-and-caveats)). Not yet measured: hot key, 3 nodes, Express end to end, SDK token reservation, soak | Run them on target hardware |
| **Leaky bucket is the "meter" form** | It admits the same requests as a token bucket of the same size; smoothing comes from a small `burst` | Queueing variant in the SDK (future work) |
| **Fallback limiter is per node** | During a Redis outage, uneven load balancing lets some identities get a little more than their share | Accepted trade-off of fail-open |
| **`@yourscope` placeholders** | See §2 | Decide the scope |

---

## 12. Working on the code

**Where things are:** the annotated directory tree is in the root [README](../README.md#repository-layout); every component's design is in [PRODUCT.md](PRODUCT.md); *why* decisions were made is in [design.md](notes/design.md) .

**Build and test**

```bash
pnpm install
pnpm test                                    # all TypeScript packages (Vitest)
JAVA_HOME=<jdk21> ./mvnw verify              # all Java modules; needs Docker (Testcontainers)
pnpm lint && pnpm typecheck
pnpm contracts:gen                           # after changing packages/contracts/openapi.yaml
pnpm docs:diagrams                           # re-render docs/diagrams from their sources
```

**Rules of the house**
- The **OpenAPI spec comes first**: change `packages/contracts/openapi.yaml`, regenerate the TypeScript types (`pnpm contracts:gen`; generated types are committed and CI checks them), then change the code.
- A new Flyway migration for every schema change; never edit an applied one.
- A change to an algorithm needs tests in `AlgorithmBoundsPropertiesTest` and a documented worked example ([ALGORITHMS.md §15](ALGORITHMS.md#15-adding-a-fifth-algorithm)).
- Every Redis-touching test uses real containers; don't mock Redis.
- Log a decision in `docs/notes/design.md`  when you choose between options.
- Maven rebuilds classes from scratch on every run (so IDE-compiled classes can't hide errors); `-Dmaven.clean.skip=true` skips that for a faster loop.

**Enabling CI.** `docs/ci/ci.yml` is ready. Create a token with the **`workflow`** scope (classic) or **Workflows: read and write** (fine-grained), then `git mv docs/ci/ci.yml .github/workflows/ci.yml`, commit and push; add branch protection requiring the `java` and `node` jobs. See [docs/ci/README.md](ci/README.md).

**Releasing the SDKs.** The Node SDK uses **Changesets** (`pnpm changeset`, then `pnpm release`). The Spring starter publishes with Maven (`./mvnw -pl packages/spring-boot-starter -am deploy`) to the client's repository; configure `distributionManagement`.

**Dependencies to keep current:** Spring Boot, Node (the SDK requires 22.19+), Next.js, Redis 7, Postgres 16, Testcontainers. Spring Boot 4 upgrade notes and the traps: [design.md](notes/design.md#spring-boot-42).

---

## 13. Knowledge-transfer plan

Suggested: three sessions of about 90 minutes, with the receiving team's engineers, ops and a security reviewer.

| Session | Content | Materials |
|---|---|---|
| **1. The product** | What it does and why; run the demo end to end; the dashboard tour | [DEMO.md](DEMO.md), the live stack |
| **2. The system** | Architecture, algorithms, failure handling, data model; read one request through the code (`CheckController` → `DecisionService` → `LuaRateLimitAlgorithm` → `token_bucket.lua`) | [PRODUCT.md](PRODUCT.md) §5–6, §9–10, §14; [ALGORITHMS.md](ALGORITHMS.md) |
| **3. Operating it** | Deploy from scratch with the client's configuration; monitoring and alerts; break Redis on purpose and watch the runbook work; rotate a key; integrate one app | this document §5–9, [benchmarks.md](notes/benchmarks.md) |

**Reading order for a new engineer:** root README → DEMO.md (act 1–5) → PRODUCT.md §1–6 → ALGORITHMS.md → PRODUCT.md §11–14 → design.md → the code.

---

## 14. Acceptance checklist

Tick each line together with the client; keep a copy with the signed handover.

**Delivery**
- [ ] Repository access granted; license decided and present (§2)
- [ ] Artifact registries agreed; images and SDK packages published from the delivery commit
- [ ] All tests pass on a clean checkout (TypeScript, Java)
- [ ] Documentation set delivered and read (§13)

**Deployment**
- [ ] Stack deployed with the **production** configuration of §5.3 (no dev default left)
- [ ] TLS in front of the limiter API and the dashboard; Redis, Postgres, 8081 and 8090 not publicly reachable
- [ ] ≥ 2 limiter nodes behind a load balancer using the readiness probe
- [ ] Bootstrap admin key revoked and removed; per-app CHECK keys issued
- [ ] Postgres backup configured **and a restore tried**

**Behaviour**
- [ ] The demo ([DEMO.md](DEMO.md)) runs on the client's environment, including **Redis stopped and restarted**
- [ ] One real application integrated in staging; a blocked request returns 429 with `Retry-After`
- [ ] Load test at the expected peak passes `steady.js` thresholds (§7.4)

**Operations**
- [ ] Prometheus scraping with credentials (if `TK_MANAGEMENT_TOKEN` is set); Grafana dashboards visible
- [ ] The alerts of §7.1 configured and one fired on purpose
- [ ] Runbook (§8) read by the on-call team
- [ ] Knowledge-transfer sessions held

**Sign-off**
- [ ] Known limitations (§11) acknowledged
- [ ] Support arrangement agreed (§2, item 6)

Signed: ______________________  (client) · ______________________  (delivering party) · Date: ____________
