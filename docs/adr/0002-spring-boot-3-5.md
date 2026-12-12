# 0002. Spring Boot 3.5.x for v1

- **Status:** Superseded by [0004](0004-spring-boot-4-2.md)
- **Date:** 2026-12-05

## Context

The project guide specifies Spring Boot 3 (Java 21). Spring Boot 4.x is the current line, and 3.5 is near or past
the end of its open-source support window.

## Decision

Build v1 on Spring Boot 3.5.16 (latest 3.x) with `resilience4j-spring-boot3`.

## Consequences

- Matches the guide and the broadest set of tutorials and docs.
- An upgrade to 4.x (Jackson 3, modularised starters, Resilience4j for Boot 4) becomes a planned milestone after v1.
