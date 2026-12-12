# Upgrade from Spring Boot 3.5 to 4.x

**Type:** Chore / maintenance · **Severity:** Medium (time-bound) · **Area:** root `pom.xml`, all Java modules
**Labels:** `chore`, `dependencies`

## What's wrong

The project uses Spring Boot 3.5.16, the newest 3.x release, to match the original guide (ADR 0002). Spring Boot 4.x is the
current line, and 3.5 is at or past the end of its open-source support window
(check https://spring.io/projects/spring-boot#support).

## Checked in Phase 8

- Spring Boot 4.2.0 is released, and so is `io.github.resilience4j:resilience4j-spring-boot4` 2.4.0 (the same version
  as the `-spring-boot3` module in use), so nothing blocks the upgrade.
- 22 Java files import `com.fasterxml.jackson.*` and need the Jackson 3 packages (`tools.jackson.*`), where checked
  `JsonProcessingException`s become unchecked and some method names change (`fieldNames()` → `propertyNames()`).
- It should be its own branch and pull request: it touches nearly every module, and mixing it into a feature or
  fix commit would make both unreviewable. Test slices, `@LocalServerPort`, `RedisProperties` and the Lettuce customizer
  move packages in Boot 4's modular starters.

## What the upgrade touches

- Jackson 2 → Jackson 3 (`com.fasterxml.jackson` → `tools.jackson` packages): DTOs, `RuleAuditRepository`,
  `ErrorResponses`, tests.
- Modular starters and auto-configuration package moves (e.g. test slices like `@DataRedisTest`).
- `resilience4j-spring-boot3` → its Boot 4 equivalent.
- The `throttlekit-spring-boot-starter` auto-configuration.

## Done when

- All modules on Boot 4.x, `./mvnw verify` green, ADR 0002 marked "Superseded" by a new ADR.
