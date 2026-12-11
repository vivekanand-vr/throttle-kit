# The limiter's management port has no authentication (and nothing enforces "internal" outside Compose)

**Type:** Security · **Severity:** Low · **Area:** limiter management port (8081), deployment
**Labels:** `security`, `ops`

## Status: the aggregator part is fixed (Phase 8)

**Fixed:** the aggregator's `/stats/*` and `/stream` (rule names, rates, most-throttled identities) now need
`Authorization: Bearer <AGGREGATOR_TOKEN>` when the token is set; the dashboard's server-side proxy sends it
(`AGGREGATOR_TOKEN` in `.env.example` and the Compose files). `/health` and `/metrics` (counters and lag) stay open for
probes and Prometheus. The bundled Compose files also publish every port on `127.0.0.1` only.

## What's still wrong

- The limiter's management port (8081) serves `/actuator/prometheus`, `/health` and `/actuator/circuitbreakers`
  without authentication. Only Prometheus should reach it.
- Without `AGGREGATOR_TOKEN` the aggregator is open. The default stays empty so local development needs no setup.
- Nothing enforces "internal" in a real deployment: there are no Kubernetes manifests or Helm chart yet.

## Suggested fix

- Kubernetes: a NetworkPolicy so only Prometheus reaches 8081 and only the dashboard reaches the aggregator.
- Optionally Spring Security basic auth on the management port, with Prometheus configured to send it.
- Make the aggregator refuse to start without a token when `NODE_ENV=production`.

## Done when

- The deployment docs say which ports must stay internal, and the manifests (or chart) enforce it.
