import type { Server } from "node:http";
import type { AddressInfo } from "node:net";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { loadConfig, parseDuration } from "../src/config.js";
import { buildServer } from "../src/http/server.js";
import { StatsStore } from "../src/stats/stats-store.js";

const store = new StatsStore(900);
let server: Server;
let base = "";

beforeAll(async () => {
  for (let i = 0; i < 5; i++) {
    store.add({ rule: "api", identity: "alice", allowed: i < 3, remaining: 0, cost: 1, latencyUs: 900, degraded: false, node: "n", ts: Date.now() - 1_000 });
  }
  server = buildServer({
    store,
    consumerStatus: () => ({ running: true, connected: true, eventsTotal: 5, lastEventAt: Date.now(), errors: 0 }),
    lag: () => 3,
    tickIntervalMs: 50,
  });
  await new Promise<void>((resolve) => server.listen(0, () => resolve()));
  base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
});

afterAll(async () => {
  await new Promise<void>((resolve) => server.close(() => resolve()));
});

describe("aggregator HTTP", () => {
  it("GET /health reports the consumer", async () => {
    const body = (await (await fetch(`${base}/health`)).json()) as { status: string; lag: number };
    expect(body.status).toBe("ok");
    expect(body.lag).toBe(3);
  });

  it("GET /stats/summary, /timeseries and /top-throttled", async () => {
    const summary = (await (await fetch(`${base}/stats/summary?window=60s`)).json()) as { total: number; windowSeconds: number };
    expect(summary.windowSeconds).toBe(60);
    expect(summary.total).toBe(5);

    const series = (await (await fetch(`${base}/stats/timeseries?window=1m&step=10s`)).json()) as unknown[];
    expect(series).toHaveLength(6);

    const top = (await (await fetch(`${base}/stats/top-throttled?ruleId=api&limit=5`)).json()) as { identity: string; blocked: number }[];
    expect(top).toEqual([{ identity: "alice", rule: "api", blocked: 2, share: 1 }]);
  });

  it("GET /stream sends tick events", async () => {
    const controller = new AbortController();
    const res = await fetch(`${base}/stream`, { signal: controller.signal });
    expect(res.headers.get("content-type")).toBe("text/event-stream");
    const reader = res.body!.getReader();
    let text = "";
    while (!text.includes("event: tick")) {
      const { value, done } = await reader.read();
      if (done) break;
      text += new TextDecoder().decode(value);
    }
    controller.abort();
    expect(text).toContain("event: tick");
    const data = JSON.parse(text.split("event: tick\ndata: ")[1]!.split("\n")[0]!) as { ts: number };
    expect(data.ts).toBeGreaterThan(0);
  });

  it("GET /metrics exposes Prometheus text", async () => {
    const text = await (await fetch(`${base}/metrics`)).text();
    expect(text).toContain("throttlekit_aggregator_events_total 5");
    expect(text).toContain("throttlekit_aggregator_lag_entries 3");
  });

  it("unknown routes and methods are JSON errors", async () => {
    expect((await fetch(`${base}/nope`)).status).toBe(404);
    expect((await fetch(`${base}/health`, { method: "POST" })).status).toBe(405);
  });
});

describe("config", () => {
  it("uses documented defaults", () => {
    const c = loadConfig({});
    expect(c.port).toBe(8090);
    expect(c.streamKey).toBe("decisions");
    expect(c.retentionMinutes).toBe(15);
  });

  it("parses durations", () => {
    expect(parseDuration("15m", 1)).toBe(900);
    expect(parseDuration("90s", 1)).toBe(90);
    expect(parseDuration("1h", 1)).toBe(3600);
    expect(parseDuration("45", 1)).toBe(45);
    expect(parseDuration("soon", 7)).toBe(7);
    expect(parseDuration(null, 7)).toBe(7);
  });
});
