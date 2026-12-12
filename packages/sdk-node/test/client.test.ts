import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { ThrottleKitClient, ThrottleKitError } from "../src/index.js";
import { MockThrottleKit, apiError, decision } from "./mock-throttlekit.js";

let server: MockThrottleKit;
let baseUrl: string;
let client: ThrottleKitClient | undefined;

beforeEach(async () => {
  server = new MockThrottleKit();
  baseUrl = await server.start();
});

afterEach(async () => {
  await client?.close();
  client = undefined;
  await server.stop();
});

function newClient(overrides: Partial<ConstructorParameters<typeof ThrottleKitClient>[0]> = {}) {
  client = new ThrottleKitClient({ baseUrl, apiKey: "tk_live_test", timeoutMs: 200, ...overrides });
  return client;
}

async function caught(promise: Promise<unknown>): Promise<ThrottleKitError> {
  try {
    await promise;
  } catch (error) {
    expect(error).toBeInstanceOf(ThrottleKitError);
    return error as ThrottleKitError;
  }
  throw new Error("expected a ThrottleKitError");
}

describe("ThrottleKitClient", () => {
  it("POSTs /v1/check with the service key and returns the decision", async () => {
    server.respond = () => ({ status: 200, body: decision({ remaining: 41 }) });

    const result = await newClient().check({
      ruleId: "public-api-default",
      identity: "key_8f2a91",
      cost: 2,
      attributes: { tier: "enterprise" },
    });

    expect(result.remaining).toBe(41);
    const [request] = server.requests;
    expect(request?.method).toBe("POST");
    expect(request?.url).toBe("/v1/check");
    expect(request?.headers.authorization).toBe("Bearer tk_live_test");
    expect(request?.headers["content-type"]).toBe("application/json");
    expect(request?.body).toEqual({
      ruleId: "public-api-default",
      identity: "key_8f2a91",
      cost: 2,
      attributes: { tier: "enterprise" },
    });
  });

  it("omits optional fields it wasn't given (ThrottleKit rejects unknown or null fields)", async () => {
    await newClient().check({ ruleId: "r", identity: "a" });
    expect(server.requests[0]?.body).toEqual({ ruleId: "r", identity: "a" });
  });

  it("keeps a path prefix in baseUrl", async () => {
    await newClient({ baseUrl: `${baseUrl}/limiter/` }).check({ ruleId: "r", identity: "a" });
    expect(server.requests[0]?.url).toBe("/limiter/v1/check");
  });

  it("reuses keep-alive connections instead of connecting per check", async () => {
    const c = newClient();
    for (let i = 0; i < 50; i++) await c.check({ ruleId: "r", identity: "a" });
    // undici may open a second socket when a check is sent the moment the previous one completes;
    // the point is that 50 checks don't mean 50 TCP handshakes.
    expect(server.connections).toBeLessThanOrEqual(2);
  });

  it("a blocked request is a decision, not an error", async () => {
    server.respond = () => ({ status: 200, body: decision({ allowed: false, remaining: 0, retryAfterMs: 12_000 }) });
    const result = await newClient().check({ ruleId: "r", identity: "a" });
    expect(result.allowed).toBe(false);
    expect(result.retryAfterMs).toBe(12_000);
  });

  it("times out after timeoutMs", async () => {
    server.respond = () => ({ status: 200, body: decision(), delayMs: 500 });
    const started = performance.now();

    const error = await caught(newClient({ timeoutMs: 50 }).check({ ruleId: "r", identity: "a" }));

    expect(error.kind).toBe("timeout");
    expect(performance.now() - started).toBeLessThan(300);
  });

  it("reports an unreachable ThrottleKit as a network error", async () => {
    await server.stop();
    const error = await caught(newClient().check({ ruleId: "r", identity: "a" }));
    expect(error.kind).toBe("network");
    server = new MockThrottleKit(); // afterEach stops it again
    await server.start();
  });

  it("surfaces ThrottleKit's error code, status and request id", async () => {
    server.respond = () => ({ status: 404, body: apiError("rule_not_found", "No rule named 'x'", "req-42") });

    const error = await caught(newClient().check({ ruleId: "x", identity: "a" }));

    expect(error.kind).toBe("http");
    expect(error.status).toBe(404);
    expect(error.code).toBe("rule_not_found");
    expect(error.requestId).toBe("req-42");
    expect(error.message).toContain("No rule named 'x'");
  });

  it("rejects a 200 that isn't a decision", async () => {
    server.respond = () => ({ status: 200, body: { hello: "world" } });
    expect((await caught(newClient().check({ ruleId: "r", identity: "a" }))).kind).toBe("invalid_response");
  });

  it("validates its options", () => {
    expect(() => new ThrottleKitClient({ baseUrl, apiKey: "" })).toThrow(/apiKey/);
    expect(() => new ThrottleKitClient({ baseUrl: "", apiKey: "k" })).toThrow(/baseUrl/);
    expect(() => new ThrottleKitClient({ baseUrl, apiKey: "k", timeoutMs: 0 })).toThrow(/timeoutMs/);
  });

  it("defaults to a 50 ms timeout", async () => {
    expect(newClient({ timeoutMs: undefined }).timeoutMs).toBe(50);
  });
});
