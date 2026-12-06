export interface Config {
  port: number;
  redisUrl: string;
  streamKey: string;
  consumerGroup: string;
  consumerName: string;
  retentionMinutes: number;
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): Config {
  return {
    port: Number(env.AGGREGATOR_PORT ?? env.PORT ?? 8090),
    redisUrl: env.REDIS_URL ?? "redis://localhost:6379",
    streamKey: env.STREAM_KEY ?? "decisions",
    consumerGroup: env.CONSUMER_GROUP ?? "aggregator",
    consumerName: env.CONSUMER_NAME ?? `aggregator-${process.pid}`,
    retentionMinutes: Number(env.RETENTION_MINUTES ?? 15),
  };
}
