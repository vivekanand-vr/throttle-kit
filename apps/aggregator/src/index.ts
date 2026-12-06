import { Redis } from "ioredis";
import { loadConfig } from "./config.js";
import { buildServer } from "./http/server.js";

const config = loadConfig();

// Connected lazily; the stream consumer (Phase 7) will start using it.
const redis = new Redis(config.redisUrl, { lazyConnect: true, maxRetriesPerRequest: 1 });

const server = buildServer();
server.listen(config.port, () => {
  console.log(`[aggregator] listening on :${config.port} (stream=${config.streamKey}, group=${config.consumerGroup})`);
});

async function shutdown(signal: string): Promise<void> {
  console.log(`[aggregator] ${signal} received, shutting down`);
  server.close();
  redis.disconnect();
  process.exit(0);
}

process.on("SIGINT", () => void shutdown("SIGINT"));
process.on("SIGTERM", () => void shutdown("SIGTERM"));
