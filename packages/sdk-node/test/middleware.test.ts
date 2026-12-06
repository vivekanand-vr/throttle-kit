import { describe, expect, it } from "vitest";
import { ThrottleKitClient, resolveOptions } from "../src/index.js";

const base = { baseUrl: "http://localhost:8080", apiKey: "tk_test", ruleId: "public-api-default" };

describe("resolveOptions", () => {
  it("applies documented defaults", () => {
    const o = resolveOptions(base);
    expect(o.onError).toBe("fail-open");
    expect(o.cost).toBe(1);
    expect(o.headers).toBe(true);
  });
});

describe("ThrottleKitClient", () => {
  it("defaults timeout to 50ms", async () => {
    const c = new ThrottleKitClient(base);
    expect(c.timeoutMs).toBe(50);
    await c.close();
  });

  it("requires apiKey", () => {
    expect(() => new ThrottleKitClient({ baseUrl: base.baseUrl, apiKey: "" })).toThrow(/apiKey/);
  });
});
