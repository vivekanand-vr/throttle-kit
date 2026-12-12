# 0004. Spring Boot 4.2

- **Status:** Accepted
- **Date:** 2026-12-12
- **Supersedes:** [0002](0002-spring-boot-3-5.md)

## Context

ADR 0002 started v1 on Spring Boot 3.5.16 and planned the move to 4.x as a milestone after v1. 3.5 is now past its
open-source support window, Boot 4.2.0 is released, and `io.github.resilience4j:resilience4j-spring-boot4` 2.4.0 exists,
so nothing blocked the upgrade. The test suite (150 tests in `limiter-service`, 23 in the starter, with real Redis,
Postgres and Toxiproxy containers) was green on 3.5 and made the migration checkable.

## Decision

Move every Java module to Spring Boot 4.2.0 in one change that contains nothing else.

What changed, so the next person doesn't rediscover it:

| Area | 3.5 | 4.2 |
|---|---|---|
| JSON | Jackson 2 (`com.fasterxml.jackson.databind`, `.core`) | Jackson 3 (`tools.jackson.databind`, `.core`); annotations keep the old package. `JsonProcessingException` is gone: `JacksonException` is unchecked, so `catch (IOException)` around `readTree`/`writeValueAsBytes` no longer compiles. `asText()` → `asString()`, `fieldNames()` → `propertyNames()`, `findValuesAsText` → `findValuesAsString` |
| Resilience4j | `resilience4j-spring-boot3` | `resilience4j-spring-boot4` (same 2.4.0) |
| Starters | `starter-web`, `starter-aop` | `starter-webmvc`, `starter-aspectj` |
| Flyway | `flyway-core` runs migrations | **Auto-configuration moved to `spring-boot-starter-flyway`.** With only `flyway-core` nothing fails at startup: migrations just don't run, and the first query fails with "relation does not exist" |
| Redis config classes | `boot.autoconfigure.data.redis.RedisProperties` | `boot.data.redis.autoconfigure.DataRedisProperties` (and the Lettuce customizer) |
| Test slices | `@DataRedisTest`, `@AutoConfigureObservability` in `spring-boot-test-autoconfigure` | `spring-boot-starter-data-redis-test` (`@DataRedisTest`), `spring-boot-starter-micrometer-metrics-test` (`@AutoConfigureMetrics`, no `tracing` switch) |
| Web server API | `boot.web.context.WebServerApplicationContext` | `boot.web.server.context.WebServerApplicationContext` |
| Testcontainers | 1.x: `junit-jupiter`, `postgresql`, `toxiproxy`; `PostgreSQLContainer<?>` | 2.x: `testcontainers-junit-jupiter`, `testcontainers-postgresql`, `testcontainers-toxiproxy`; `org.testcontainers.postgresql.PostgreSQLContainer` is not generic |
| Validation | `@Valid List<X>` | Hibernate Validator warns; write `List<@Valid X>` |

## Consequences

- Verified: both modules' tests, the packaged jar against real Redis and Postgres (start-up, a limit of 3 giving
  allow/allow/allow/block/block, unknown JSON fields still rejected, the management token, unchanged metric names,
  no warnings in the log), and the Docker image build.
- The Flyway trap above is the one to remember: it is silent. Any future module that uses a database needs the starter.
- Everything outside the JVM is unaffected (the SDKs, aggregator and dashboard talk to the HTTP API, whose contract did
  not change).
