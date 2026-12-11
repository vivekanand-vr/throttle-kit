export interface Config {
  port: number;
  redisUrl: string;
  streamKey: string;
  consumerGroup: string;
  consumerName: string;
  retentionMinutes: number;
  /** If set, /stats/* and /stream need "Authorization: Bearer <token>". Empty: open (trusted network only). */
  authToken: string;
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): Config {
  return {
    port: Number(env.AGGREGATOR_PORT ?? env.PORT ?? 8090),
    redisUrl: env.REDIS_URL ?? "redis://localhost:6379",
    streamKey: env.STREAM_KEY ?? "decisions",
    consumerGroup: env.CONSUMER_GROUP ?? "aggregator",
    // Stable by default, so a restarted aggregator re-reads its own pending entries.
    consumerName: env.CONSUMER_NAME ?? env.HOSTNAME ?? "aggregator-1",
    retentionMinutes: Number(env.RETENTION_MINUTES ?? 15),
    authToken: env.AGGREGATOR_TOKEN ?? "",
  };
}

/** "15m", "60s", "1h" or plain seconds → seconds. Returns `fallback` if it can't be parsed. */
export function parseDuration(value: string | null, fallback: number): number {
  if (!value) return fallback;
  const match = /^(\d+)\s*(s|m|h)?$/.exec(value.trim());
  if (!match) return fallback;
  const n = Number(match[1]);
  const unit = match[2] ?? "s";
  return n * (unit === "h" ? 3600 : unit === "m" ? 60 : 1);
}
