# Decision metrics are looked up on every call

**Type:** Performance · **Severity:** Low · **Area:** `decision/DecisionService.java`
**Labels:** `performance`, `observability`

## What's wrong

Every `/v1/check` calls `Timer.builder(...).tags(...).register(meters)` and
`Counter.builder(...).register(meters)`. Micrometer returns the existing meter, but it builds a new
`Meter.Id` and does a map lookup each time, which means allocation on the hottest path.

## Suggested fix

Cache meters per (rule, algorithm, outcome) in a `ConcurrentHashMap`, or pre-build them with
`Timer.builder(...).withRegistry(meters)` (`MeterProvider`), so the hot path only does a cheap lookup.
Measure with JFR allocation profiling in Phase 8.

## Done when

- A JFR allocation profile of a k6 run shows no `Meter.Id` allocations from `DecisionService`.
