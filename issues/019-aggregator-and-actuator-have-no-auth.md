# The aggregator API and the limiter's management port have no authentication

**Type:** Security · **Severity:** Low · **Area:** `apps/aggregator`, limiter management port (8081)
**Labels:** `security`, `ops`

## What's wrong

- The aggregator's `/stats/*`, `/stream` and `/metrics` answer anyone who can reach port 8090. They show
  rule names, decision rates and the most-throttled identities (hashed by the SDKs, but not when callers
  send raw identities).
- The limiter's management port (8081) serves `/actuator/prometheus`, `/health` and
  `/actuator/circuitbreakers` without authentication.

Both are meant to be internal: the dashboard reaches the aggregator through its own authenticated proxy,
and only Prometheus should scrape 8081. Since Phase 8, Docker Compose publishes every port on 127.0.0.1
only, so neither is reachable from the LAN in local development. Nothing enforces "internal" in any other
deployment.

## Suggested fix

- Kubernetes: a NetworkPolicy so only the dashboard can reach the aggregator and only Prometheus reaches 8081.
- Optionally a shared bearer token for the aggregator (`AGGREGATOR_TOKEN`, sent by the dashboard proxy),
  so it is safe even without network policies.

## Done when

- The deployment docs say which ports must stay internal, and the Helm chart or manifests enforce it.
