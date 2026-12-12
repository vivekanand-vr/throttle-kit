import type { Server } from "node:http";
import type { AddressInfo } from "node:net";
import express, { type ErrorRequestHandler } from "express";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { normalizeIdentity, throttle, type ThrottleMiddlewareOptions } from "../src/index.js";
import { MockThrottleKit, apiError, decision } from "./mock-throttlekit.js";

let limiter: MockThrottleKit;
let limiterUrl: string;
let app: Server | undefined;
let appUrl: string;
let middleware: ReturnType<typeof throttle> | undefined;

beforeEach(async () => {
  limiter = new MockThrottleKit();
  limiterUrl = await limiter.start();
});

afterEach(async () => {
  await middleware?.client.close();
  middleware = undefined;
  if (app) await new Promise<void>((resolve) => app!.close(() => resolve()));
  app = undefined;
  await limiter.stop();
});

/** An Express app with the middleware in front of GET /orders. */
async function startApp(options: Partial<ThrottleMiddlewareOptions> = {}) {
  middleware = throttle({
    baseUrl: limiterUrl,
    apiKey: "tk_live_test",
    timeoutMs: 100,
    ruleId: "public-api-default",
    onLimiterError: () => {},
    ...options,
  } as ThrottleMiddlewareOptions);
  const server = express();
  server.use(middleware);
  server.get("/orders", (_req, res) => {
    res.json({ ok: true, rateLimit: res.locals.rateLimit ?? null });
  });
  const errors: ErrorRequestHandler = (err: Error, _req, res, _next) => {
    res.status(500).json({ appError: err.message });
  };
  server.use(errors);
  await new Promise<void>((resolve) => {
    app = server.listen(0, "127.0.0.1", () => resolve());
  });
  appUrl = `http://127.0.0.1:${(app!.address() as AddressInfo).port}`;
}

const get = (headers: Record<string, string> = {}) => fetch(`${appUrl}/orders`, { headers });

describe("throttle() middleware", () => {
  it("allowed: passes through and sets X-RateLimit headers", async () => {
    limiter.respond = () => ({ status: 200, body: decision({ limit: 100, remaining: 63, resetAt: 1_764_932_460 }) });
    await startApp();

    const res = await get();

    expect(res.status).toBe(200);
    expect(res.headers.get("x-ratelimit-limit")).toBe("100");
    expect(res.headers.get("x-ratelimit-remaining")).toBe("63");
    expect(res.headers.get("x-ratelimit-reset")).toBe("1764932460");
    expect(res.headers.get("retry-after")).toBeNull();
    const body = (await res.json()) as { rateLimit: { remaining: number } };
    expect(body.rateLimit.remaining).toBe(63); // decision available on res.locals.rateLimit
  });

  it("blocked: 429 with Retry-After rounded up to whole seconds", async () => {
    limiter.respond = () => ({ status: 200, body: decision({ allowed: false, remaining: 0, retryAfterMs: 11_200 }) });
    await startApp();

    const res = await get();

    expect(res.status).toBe(429);
    expect(res.headers.get("retry-after")).toBe("12");
    expect(res.headers.get("x-ratelimit-remaining")).toBe("0");
    expect(await res.json()).toEqual({
      error: "rate_limited",
      message: "Rate limit of 100 exceeded",
      retryAfterSeconds: 12,
    });
  });

  it("blocked: a custom onBlocked response, Retry-After still set", async () => {
    limiter.respond = () => ({ status: 200, body: decision({ allowed: false, retryAfterMs: 500 }) });
    await startApp({ onBlocked: (_req, res, d) => void res.status(429).send(`slow down (${d.limit})`) });

    const res = await get();

    expect(res.status).toBe(429);
    expect(await res.text()).toBe("slow down (100)");
    expect(res.headers.get("retry-after")).toBe("1");
  });

  it("sends identity, rule, cost and tier from the request", async () => {
    await startApp({
      ruleId: (req) => (req.path.startsWith("/orders") ? "orders" : "other"),
      identify: (req) => req.header("x-api-key"),
      cost: () => 3,
      attributes: () => ({ tier: "enterprise" }),
    });

    await get({ "x-api-key": "key_8f2a91" });

    expect(limiter.requests[0]?.body).toEqual({
      ruleId: "orders",
      identity: "key_8f2a91",
      cost: 3,
      attributes: { tier: "enterprise" },
    });
  });

  it("defaults the identity to req.ip, and uses 'unknown' when there's none", async () => {
    await startApp();
    await get();
    expect(limiter.requests[0]?.body.identity).toMatch(/127\.0\.0\.1/);

    await middleware!.client.close();
    middleware = undefined;
    await new Promise<void>((resolve) => app!.close(() => resolve()));
    await startApp({ identify: () => undefined });
    await get();
    expect(limiter.requests[1]?.body.identity).toBe("unknown");
  });

  it("hashes identities ThrottleKit would reject, so they can't cause a 400", async () => {
    await startApp({ identify: (req) => req.header("x-user") });

    await get({ "x-user": "Jane Doe <jane@example.com>" });

    const sent = limiter.requests[0]?.body.identity as string;
    expect(sent).toMatch(/^h:[0-9a-f]{64}$/);
    expect(sent).toBe(normalizeIdentity("Jane Doe <jane@example.com>"));
    expect(normalizeIdentity("key_8f2a91")).toBe("key_8f2a91");
    expect(normalizeIdentity("a".repeat(129))).toMatch(/^h:/);
  });

  it("fail-open (default): ThrottleKit down → request goes through, no rate-limit headers", async () => {
    await startApp({ baseUrl: "http://127.0.0.1:1" });

    const res = await get();

    expect(res.status).toBe(200);
    expect(res.headers.get("x-ratelimit-limit")).toBeNull();
  });

  it("fail-closed: ThrottleKit slow → 503 with Retry-After: 1", async () => {
    limiter.respond = () => ({ status: 200, body: decision(), delayMs: 500 });
    await startApp({ onError: "fail-closed", timeoutMs: 50 });

    const res = await get();

    expect(res.status).toBe(503);
    expect(res.headers.get("retry-after")).toBe("1");
    expect(((await res.json()) as { error: string }).error).toBe("limiter_unavailable");
  });

  it("misconfiguration (unknown rule) follows onError and is reported to onLimiterError", async () => {
    limiter.respond = () => ({ status: 404, body: apiError("rule_not_found", "No rule named 'public-api-default'") });
    const onLimiterError = vi.fn();
    await startApp({ onError: "fail-closed", onLimiterError });

    const res = await get();

    expect(res.status).toBe(503);
    expect(onLimiterError).toHaveBeenCalledOnce();
    expect(onLimiterError.mock.calls[0]?.[0].code).toBe("rule_not_found");
  });

  it("a rule disabled in ThrottleKit lets requests through, even when fail-closed", async () => {
    limiter.respond = () => ({ status: 409, body: apiError("rule_disabled") });
    const onLimiterError = vi.fn();
    await startApp({ onError: "fail-closed", onLimiterError });

    expect((await get()).status).toBe(200);
    expect(onLimiterError).not.toHaveBeenCalled();
  });

  it("a degraded decision from ThrottleKit is applied like any other", async () => {
    limiter.respond = () => ({ status: 200, body: decision({ allowed: false, degraded: true, retryAfterMs: 1000 }) });
    await startApp();
    expect((await get()).status).toBe(429);
  });

  it("headers: false leaves responses untouched", async () => {
    await startApp({ headers: false });
    expect((await get()).headers.get("x-ratelimit-limit")).toBeNull();
  });

  it("skip() bypasses the limiter entirely", async () => {
    await startApp({ skip: () => true });
    expect((await get()).status).toBe(200);
    expect(limiter.requests).toHaveLength(0);
  });

  it("a bug in an option callback reaches Express' error handler, not onError", async () => {
    await startApp({
      identify: () => {
        throw new Error("identify exploded");
      },
    });
    const res = await get();
    expect(res.status).toBe(500);
    expect(((await res.json()) as { appError: string }).appError).toBe("identify exploded");
  });

  it("rejects an invalid cost before calling ThrottleKit", async () => {
    await startApp({ cost: () => 0 });
    expect((await get()).status).toBe(500);
    expect(limiter.requests).toHaveLength(0);
  });

  it("validates onError at setup", () => {
    expect(() =>
      throttle({ baseUrl: limiterUrl, apiKey: "k", ruleId: "r", onError: "maybe" as never }),
    ).toThrow(/onError/);
  });

  it("can share one client between several middlewares", async () => {
    const shared = throttle({ baseUrl: limiterUrl, apiKey: "k", ruleId: "a" }).client;
    const other = throttle({ client: shared, ruleId: "b" });
    expect(other.client).toBe(shared);
    await shared.close();
  });
});
