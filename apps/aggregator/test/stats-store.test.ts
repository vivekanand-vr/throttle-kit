import { describe, expect, it } from "vitest";
import type { DecisionEvent } from "../src/events.js";
import { percentileMs, StatsStore } from "../src/stats/stats-store.js";

const NOW = 1_764_932_460_500; // half-way through a second

function event(overrides: Partial<DecisionEvent> = {}): DecisionEvent {
  return {
    rule: "api",
    identity: "alice",
    allowed: true,
    remaining: 1,
    cost: 1,
    latencyUs: 800,
    degraded: false,
    node: "n1",
    ts: NOW - 1_000, // in the last complete second
    ...overrides,
  };
}

describe("StatsStore", () => {
  it("summarises rates per second over the window", () => {
    const store = new StatsStore(900, () => NOW);
    for (let i = 0; i < 30; i++) store.add(event({ ts: NOW - 1_000 - (i % 10) * 1_000 })); // spread over 10 s
    for (let i = 0; i < 10; i++) store.add(event({ allowed: false, degraded: true }));

    const s = store.summary(10);

    expect(s.allowedPerSec).toBe(3);
    expect(s.blockedPerSec).toBe(1);
    expect(s.degradedPerSec).toBe(1);
    expect(s.total).toBe(40);
  });

  it("estimates p50 and p99 from the latency histogram (bucket upper bounds)", () => {
    const store = new StatsStore(900, () => NOW);
    for (let i = 0; i < 99; i++) store.add(event({ latencyUs: 400 })); // ≤ 0.5 ms bucket
    store.add(event({ latencyUs: 4_000 })); // ≤ 5 ms bucket

    const s = store.summary(60);
    expect(s.p50Ms).toBe(0.5);
    expect(s.p99Ms).toBe(0.5);
    store.add(event({ latencyUs: 4_000 }));
    expect(store.summary(60).p99Ms).toBe(5);
    expect(percentileMs([0, 0], 0.5)).toBe(0);
  });

  it("builds a time series in steps", () => {
    const store = new StatsStore(900, () => NOW);
    store.add(event({ ts: NOW - 1_000 }));
    store.add(event({ ts: NOW - 1_000, allowed: false }));
    store.add(event({ ts: NOW - 6_000 }));

    const points = store.timeseries(10, 5);

    expect(points).toHaveLength(2);
    expect(points[1]).toMatchObject({ allowedPerSec: 0.2, blockedPerSec: 0.2 }); // last 5 s: 1 + 1
    expect(points[0]).toMatchObject({ allowedPerSec: 0.2, blockedPerSec: 0 }); // first 5 s: 1
  });

  it("ranks the most-blocked identities, per rule or overall, with their share", () => {
    const store = new StatsStore(900, () => NOW);
    for (let i = 0; i < 6; i++) store.add(event({ allowed: false, identity: "key_8f2a" }));
    for (let i = 0; i < 3; i++) store.add(event({ allowed: false, identity: "203.0.113.9" }));
    store.add(event({ allowed: false, identity: "carol", rule: "login" }));
    store.add(event({ allowed: true, identity: "dave" }));

    const top = store.topThrottled(10, 900);
    expect(top.map((t) => [t.identity, t.blocked])).toEqual([["key_8f2a", 6], ["203.0.113.9", 3], ["carol", 1]]);
    expect(top[0]!.share).toBe(0.6);

    const login = store.topThrottled(10, 900, "login");
    expect(login).toEqual([{ identity: "carol", rule: "login", blocked: 1, share: 1 }]);
  });

  it("keeps memory bounded: thousands of distinct identities still yield the true heavy hitter", () => {
    const store = new StatsStore(900, () => NOW);
    for (let i = 0; i < 5_000; i++) store.add(event({ allowed: false, identity: `bot_${i}` }));
    for (let i = 0; i < 500; i++) store.add(event({ allowed: false, identity: "attacker" }));
    expect(store.topThrottled(1, 900)[0]!.identity).toBe("attacker");
  });

  it("ignores events older than the retention window and clamps future timestamps", () => {
    let now = NOW;
    const store = new StatsStore(60, () => now);
    store.add(event({ ts: NOW - 120_000 })); // too old
    store.add(event({ ts: NOW + 5_000 })); // clock ahead on a limiter node: counted as now
    expect(store.totalEvents).toBe(1);

    now += 1_000;
    expect(store.tick().allowed).toBe(1);
  });

  it("tick() reports the last complete second, broken down by rule", () => {
    const store = new StatsStore(900, () => NOW);
    store.add(event({ rule: "a" }));
    store.add(event({ rule: "b", allowed: false }));
    store.add(event({ ts: NOW })); // current, incomplete second: not in this tick

    const tick = store.tick();
    expect(tick.ts).toBe(Math.floor(NOW / 1000) - 1);
    expect(tick.allowed).toBe(1);
    expect(tick.blocked).toBe(1);
    expect(tick.byRule).toEqual({ a: { allowed: 1, blocked: 0 }, b: { allowed: 0, blocked: 1 } });
  });
});
