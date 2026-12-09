# Prometheus always shows one limiter target as down

**Type:** Chore · **Severity:** Low · **Area:** `deploy/prometheus/prometheus.yml`
**Labels:** `chore`, `observability`

## What's wrong

The `limiter-service` job scrapes both `host.docker.internal:8081` (limiter run from the IDE) and
`limiter:8081` (limiter in Docker). Only one of them exists at a time, so one target is always `DOWN`.
That's noise, and it will trigger "target down" alerts once alerts exist.

## Suggested fix

Two scrape configs selected by compose profile, or a `file_sd_configs` file that `pnpm infra:up` and
`pnpm stack:up` each write. The simplest option is two jobs with clear names (`limiter-local`,
`limiter-docker`), with the README explaining which one applies.

## Done when

- In each setup (`infra:up` with the IDE, and `stack:up`), Prometheus shows no DOWN targets that are expected to be down.
