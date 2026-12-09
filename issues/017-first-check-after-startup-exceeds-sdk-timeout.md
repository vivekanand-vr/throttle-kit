# The limiter's first check after startup takes longer than the SDK's 50 ms timeout

**Type:** Bug (performance) · **Severity:** Medium · **Area:** `apps/limiter-service` startup, Node SDK default `timeoutMs`
**Labels:** `bug`, `performance`, `startup`

## What's wrong

Right after the limiter starts, the first `/v1/check` takes longer than 50 ms. With the Node SDK's default
`timeoutMs: 50`, that request **fails open**: it gets through without rate-limit headers, and ThrottleKit
still counts it.

## Evidence (Phase 5 end-to-end run)

A fresh Express app against a freshly started limiter (`spring-boot:test-run`), 7 requests with limit 5:

```
HTTP/1.1 200 OK  remaining=        ← no headers: the SDK timed out and failed open
HTTP/1.1 200 OK  remaining=3       ← the server still counted request 1
...
[throttlekit] could not get a decision: ThrottleKit did not answer within 50 ms
```

Isolated it: once the limiter has served one check, a **new** app process with a **new** TCP connection and
a **new, uncached** service key gets its first answer within 50 ms. So the slow part is the limiter's cold
start (first request through Tomcat, Spring MVC and Jackson, JIT, rule-cache miss, first `EVALSHA`), not the SDK.

## Why it matters

Every limiter deploy or restart lets the first request(s) per node through unlimited and unlabelled. Under
a rolling deploy with real traffic, that's a burst on each new node.

## Suggested fix

Server side (preferred):
- Warm up before reporting ready: preload all rules into `RuleCache`, load the Lua scripts, and run a few
  internal decisions on a throwaway key so the hot path is JIT-compiled and its classes are loaded.
- Only then mark the readiness probe UP (Spring Boot `ApplicationAvailability` / `ReadinessState`), so load
  balancers don't send traffic to a cold node.

SDK side (optional): a longer timeout for the very first check of a client (e.g. 250 ms), since a new
connection is also a little slower.

## Done when

- Measured: the first `/v1/check` after startup answers within 50 ms (k6 or a test right after boot).
- The readiness probe reports UP only after warm-up.
