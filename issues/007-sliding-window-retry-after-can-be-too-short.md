# Sliding window: retryAfter is sometimes too short

**Type:** Bug (UX) · **Severity:** Low · **Area:** `sliding_window.lua`
**Labels:** `bug`, `api`

## What's wrong

When the current window alone is already full (`room = limit - cur - cost < 0`), the script returns
`retry_ms = reset_ms`, the time until the next window starts. That's only a lower bound: at the start of
the next window, the full current window becomes `prev` with weight ≈ 1, so the request is usually
**still blocked**. A client that honours `Retry-After` gets a second 429.

The comment in the script already says "lower bound".

## Suggested fix

Compute the real time: in the next window, `estimate(t) = cur_next + cur × (1 - t / window)`, so solve
`cur × (1 - t / window) + cost ≤ limit` for `t` and add the time until the next window starts.

## Done when

- A jqwik property: for the sliding window, if blocked, retrying after exactly `retryAfterMs` succeeds
  (this property already exists for the other three algorithms in `AlgorithmBoundsPropertiesTest`).
