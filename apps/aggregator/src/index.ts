import { Redis } from "ioredis";
import { loadConfig } from "./config.js";
import { DecisionConsumer } from "./consumer/decision-consumer.js";
import { buildServer } from "./http/server.js";
import { StatsStore } from "./stats/stats-store.js";

const config = loadConfig();
const store = new StatsStore(config.retentionMinutes * 60);

// Two connections: the consumer's BLOCKing reads would otherwise stall everything else.
const streamRedis = new Redis(config.redisUrl, { maxRetriesPerRequest: null, lazyConnect: false });
const adminRedis = new Redis(config.redisUrl, { maxRetriesPerRequest: 1 });
streamRedis.on("error", () => {}); // reported by the consumer, with backoff
adminRedis.on("error", () => {});

const consumer = new DecisionConsumer(streamRedis, store, {
  streamKey: config.streamKey,
  group: config.consumerGroup,
  consumer: config.consumerName,
});
consumer.start();

let lag: number | null = null;
const lagTimer = setInterval(async () => {
  try {
    const groups = (await adminRedis.xinfo("GROUPS", config.streamKey)) as unknown[][];
    const mine = groups.find((g) => g[g.indexOf("name") + 1] === config.consumerGroup);
    const value = mine ? mine[mine.indexOf("lag") + 1] : null;
    lag = typeof value === "number" ? value : value === null ? null : Number(value);
  } catch {
    lag = null;
  }
}, 5_000);

const server = buildServer({ store, consumerStatus: () => consumer.status(), lag: () => lag, authToken: config.authToken });
server.listen(config.port, () => {
  const auth = config.authToken ? "token required for /stats and /stream" : "no token: keep this port internal";
  console.log(`[aggregator] listening on :${config.port} (stream=${config.streamKey}, group=${config.consumerGroup}, consumer=${config.consumerName}, ${auth})`);
});

async function shutdown(signal: string): Promise<void> {
  console.log(`[aggregator] ${signal} received, shutting down`);
  clearInterval(lagTimer);
  server.close();
  await consumer.stop();
  adminRedis.disconnect();
  process.exit(0);
}

process.on("SIGINT", () => void shutdown("SIGINT"));
process.on("SIGTERM", () => void shutdown("SIGTERM"));
