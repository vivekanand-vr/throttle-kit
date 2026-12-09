# Dashboard health check guesses the limiter's management port

**Type:** Bug · **Severity:** Low · **Area:** `apps/dashboard/app/api/health/route.ts`
**Labels:** `bug`, `dashboard`

## What's wrong

```ts
probe(`${env.limiterUrl.replace(":8080", ":8081")}/actuator/health`)
```

The management URL is derived by string replacement. It breaks when `LIMITER_URL` uses another port, has
no explicit port (behind a proxy), or contains ":8080" somewhere else.

## Suggested fix

Add a `LIMITER_MANAGEMENT_URL` env var (default `http://localhost:8081`) to `lib/env.ts`,
`.env.example` and `docker-compose.apps.yml`, and probe that.

## Done when

- No string replacement on URLs; the setting is documented in docs §17.3.
