# A request whose cost exceeds the limit is blocked forever, with a misleading retryAfter

**Type:** Bug · **Severity:** Medium · **Area:** Lua scripts, `DecisionService`, `/v1/check`
**Labels:** `bug`, `api`

## What's wrong

`/v1/check` accepts `cost` from 1 to 1000. If a rule's capacity (token or leaky bucket) or limit (window
algorithms) is smaller than `cost`, the request can **never** be admitted. The response still says
`allowed: false` with a finite `retryAfterMs` (token bucket: `(cost - tokens) / rate`), so a client that
honours `Retry-After` waits and retries forever.

Example: rule `TOKEN_BUCKET`, limit 10 per 60 s, and `cost: 50` → always blocked, `retryAfterMs` ≈ 240,000.

## Why it matters

The caller can't tell "wait and retry" apart from "this will never work", so it loops forever.

## Suggested fix

Check in `DecisionService`, before calling Redis: if `cost` > the effective capacity/limit, return
`400 cost_exceeds_limit` with a message naming the maximum. Doing it in Java keeps the scripts simple
and saves a Redis round trip.

## Done when

- `/v1/check` returns `400 cost_exceeds_limit` when cost > capacity/limit, for all four algorithms.
- The error code is added to `packages/contracts/openapi.yaml`.
