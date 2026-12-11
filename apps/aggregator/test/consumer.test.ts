import { Redis } from "ioredis";
import { GenericContainer, type StartedTestContainer } from "testcontainers";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { DecisionConsumer } from "../src/consumer/decision-consumer.js";
import { parseEntry } from "../src/events.js";
import { StatsStore } from "../src/stats/stats-store.js";

let container: StartedTestContainer;
let url: string;

beforeAll(async () => {
  container = await new GenericContainer("redis:7-alpine").withExposedPorts(6379).start();
  url = `redis://${container.getHost()}:${container.getMappedPort(6379)}`;
}, 120_000);

afterAll(async () => {
  await container?.stop();
});

/** Same fields as the limiter's DecisionEventPublisher. */
async function publish(redis: Redis, stream: string, identity: string, ok: boolean) {
  await redis.xadd(stream, "*", "rule", "api", "id", identity, "ok", ok ? "1" : "0", "rem", "0", "cost", "1",
    "lat_us", "700", "deg", "0", "node", "n1", "ts", String(Date.now()));
}

async function waitFor(condition: () => boolean | Promise<boolean>, timeoutMs = 10_000) {
  const start = Date.now();
  while (!(await condition())) {
    if (Date.now() - start > timeoutMs) throw new Error("timed out");
    await new Promise((r) => setTimeout(r, 50));
  }
}

describe("DecisionConsumer (real Redis)", () => {
  it("consumes the limiter's entries into the stats store and acknowledges them", async () => {
    const stream = `decisions-${Date.now()}`;
    const writer = new Redis(url);
    const store = new StatsStore(900);
    const consumer = new DecisionConsumer(new Redis(url, { maxRetriesPerRequest: null }), store, {
      streamKey: stream, group: "aggregator", consumer: "c1", blockMs: 200,
    });
    consumer.start();
    await waitFor(async () => (await writer.exists(stream)) === 1); // group created with MKSTREAM

    for (let i = 0; i < 50; i++) await publish(writer, stream, `id${i % 5}`, i % 2 === 0);

    await waitFor(() => consumer.status().eventsTotal === 50);
    const pending = (await writer.xpending(stream, "aggregator")) as [number, ...unknown[]];
    expect(pending[0]).toBe(0);
    expect(consumer.status().connected).toBe(true);
    await consumer.stop();
    writer.disconnect();
    await waitFor(() => store.totalEvents === 50);
  });

  it("after a crash, re-reads entries it received but never acknowledged", async () => {
    const stream = `decisions-${Date.now()}-pending`;
    const writer = new Redis(url);
    await writer.xgroup("CREATE", stream, "aggregator", "$", "MKSTREAM");
    for (let i = 0; i < 10; i++) await publish(writer, stream, `id${i}`, false);
    // a previous incarnation of consumer "c1" read them, then crashed before XACK
    await writer.xreadgroup("GROUP", "aggregator", "c1", "COUNT", 100, "STREAMS", stream, ">");

    const store = new StatsStore(900);
    const consumer = new DecisionConsumer(new Redis(url, { maxRetriesPerRequest: null }), store, {
      streamKey: stream, group: "aggregator", consumer: "c1", blockMs: 200,
    });
    consumer.start();

    await waitFor(() => consumer.status().eventsTotal === 10);
    await consumer.stop();
    writer.disconnect();
  });

  it("skips malformed entries instead of failing", () => {
    expect(parseEntry(["rule", "api"])).toBeNull();
    expect(parseEntry(["rule", "api", "id", "a", "ok", "1", "ts", "not-a-number"])).toBeNull();
    expect(parseEntry(["rule", "api", "id", "a", "ok", "1", "ts", "1764932448123"])?.allowed).toBe(true);
  });
});
