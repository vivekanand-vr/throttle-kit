# @yourscope/throttlekit-node

Node.js client and Express middleware for [ThrottleKit](../../docs/PRODUCT.md), a self-hosted
distributed rate limiter. One install, one middleware.

```bash
npm install @yourscope/throttlekit-node
```

```ts
import express from "express";
import { throttle } from "@yourscope/throttlekit-node";

const app = express();
app.use(
  throttle({
    baseUrl: "http://localhost:8080",
    apiKey: process.env.THROTTLEKIT_KEY!,           // a service key with CHECK scope
    ruleId: "public-api-default",
    identify: (req) => req.header("x-api-key"),     // default: req.ip
  }),
);
app.get("/orders", (_req, res) => res.json({ ok: true }));
```

A blocked caller gets:

```http
HTTP/1.1 429 Too Many Requests
X-RateLimit-Limit: 100
X-RateLimit-Remaining: 0
X-RateLimit-Reset: 1764932460
Retry-After: 12

{ "error": "rate_limited", "message": "Rate limit of 100 exceeded", "retryAfterSeconds": 12 }
```

Requires Node.js **22.19+** (undici 8) and works with Express 4 and 5.

## Options

| Option | Type | Default | Purpose |
|---|---|---|---|
| `baseUrl` | string | — | ThrottleKit URL. A path prefix is kept (`https://gw/limiter`) |
| `apiKey` | string | — | Service key with `CHECK` scope |
| `client` | `ThrottleKitClient` | — | Instead of `baseUrl`/`apiKey`: share one client (one connection pool) between middlewares |
| `ruleId` | string \| `(req) => string` | — | Rule to apply |
| `identify` | `(req) => string \| undefined` | `req.ip` | Who is being limited. Missing identities share the bucket `"unknown"` |
| `cost` | number \| `(req) => number` | `1` | Units per request, 1–1000 |
| `attributes` | `(req) => { tier? }` | — | Matches tier overrides, e.g. `{ tier: req.user.plan }` |
| `onError` | `"fail-open"` \| `"fail-closed"` | `"fail-open"` | When ThrottleKit can't decide (see below) |
| `timeoutMs` | number | `50` | Per-check timeout |
| `connections` | number | `64` | Max keep-alive connections to ThrottleKit |
| `headers` | boolean | `true` | Set `X-RateLimit-Limit`, `-Remaining`, `-Reset` |
| `onBlocked` | `(req, res, decision) => void` | 429 JSON | Custom response for blocked requests (`Retry-After` is already set) |
| `onLimiterError` | `(error, req) => void` | `console.warn`, max once per 10 s | Called when ThrottleKit couldn't decide |
| `skip` | `(req) => boolean` | — | Don't rate-limit some requests, e.g. health checks |

The decision is available to your handlers as `res.locals.rateLimit`.

## What happens when

| Situation | Response |
|---|---|
| Allowed | `next()`, with `X-RateLimit-*` headers |
| Blocked | `429` with `Retry-After` (seconds, rounded up), or your `onBlocked` |
| Rule disabled in ThrottleKit | Allowed: the rule was switched off on purpose |
| ThrottleKit unreachable, too slow (`timeoutMs`) or answering with an error | `onError`: `fail-open` calls `next()`; `fail-closed` sends `503` with `Retry-After: 1`. The cause goes to `onLimiterError` |
| ThrottleKit's Redis is down | Not your concern: ThrottleKit applies the rule's own failure policy and answers with `degraded: true` |

There are two failure settings on purpose. The **rule's** `failureMode` (set in ThrottleKit) covers
ThrottleKit's Redis failing. The SDK's **`onError`** covers your app not reaching ThrottleKit at all.

**Identities** that ThrottleKit wouldn't accept (over 128 characters, or characters outside
`A–Z a–z 0–9 . _ : @ / -`) are sent as `h:<sha256>`, so any header value works and maps to the same
bucket every time. `normalizeIdentity()` is exported if you need the same value elsewhere.

**No retries.** A retry would double the latency of your request, and its answer would be stale by then.

**Behind a proxy**, `req.ip` is the proxy's address unless you configure Express'
[`trust proxy`](https://expressjs.com/en/guide/behind-proxies.html), or pass `identify` explicitly.

## Using the client directly (Fastify, Koa, plain Node)

```ts
import { ThrottleKitClient, ThrottleKitError } from "@yourscope/throttlekit-node";

const client = new ThrottleKitClient({ baseUrl: "http://localhost:8080", apiKey: process.env.THROTTLEKIT_KEY! });

try {
  const decision = await client.check({ ruleId: "search", identity: "user_42", cost: 1 });
  if (!decision.allowed) { /* 429, Retry-After: decision.retryAfterMs */ }
} catch (error) {
  if (error instanceof ThrottleKitError) {
    // error.kind: "timeout" | "network" | "http" | "invalid_response"
    // error.status / error.code / error.requestId for "http"
  }
}

await client.close(); // on shutdown
```

## Releasing

Rename the `@yourscope` scope to your npm user or organisation first, then from the repo root:

```bash
pnpm changeset             # describe the change, pick the version bump
pnpm changeset version     # bump version + write CHANGELOG.md
pnpm release               # build + publish (scoped packages need publishConfig.access: public, already set)
```

To try a release without publishing: `pnpm --filter @yourscope/throttlekit-node pack`, then
`npm install ./yourscope-throttlekit-node-<version>.tgz` in any app.
