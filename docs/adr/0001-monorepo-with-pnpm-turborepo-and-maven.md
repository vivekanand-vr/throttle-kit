# 0001. Monorepo with pnpm + Turborepo for TypeScript and Maven for Java

- **Status:** Accepted
- **Date:** 2026-12-05

## Context

ThrottleKit has Java modules (limiter service, Spring Boot starter, Spring demo) and TypeScript packages
(aggregator, dashboard, Node SDK, contracts, Express demo). They share one API contract and change together.

## Decision

- One repository. `apps/` for runnable services, `packages/` for libraries, `examples/` for SDK proofs.
- TypeScript: pnpm workspaces + Turborepo (task graph, caching).
- Java: a Maven multi-module build with a root parent POM inheriting `spring-boot-starter-parent`, plus the Maven wrapper.
- Each Java module has a thin `package.json` that calls Maven through `scripts/mvn.mjs`, so `pnpm build` and `pnpm test` cover both ecosystems.
- `packages/contracts/openapi.yaml` is the API source of truth.

## Consequences

- One PR can change the API, the service and the SDK together.
- Two native build tools to learn, but neither is bent into handling the other's language.
- CI uses path filters so a TypeScript-only change doesn't run the Java build.
