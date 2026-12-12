import type { Redis } from "ioredis";
import { parseEntry } from "../events.js";
import type { StatsStore } from "../stats/stats-store.js";

type StreamReply = [stream: string, entries: [id: string, fields: string[]][]][] | null;

export interface ConsumerStatus {
  running: boolean;
  connected: boolean;
  eventsTotal: number;
  lastEventAt: number | null;
  errors: number;
}

export interface ConsumerOptions {
  streamKey: string;
  group: string;
  consumer: string;
  batchSize?: number;
  blockMs?: number;
  log?: (message: string) => void;
}

/**
 * Reads the `decisions` stream with a consumer group (XREADGROUP + XACK) and feeds the stats store.
 *
 * - Group created on first run (`MKSTREAM`), starting with new entries (`$`).
 * - On start, it first re-reads this consumer's *pending* entries (delivered but never acknowledged,
 *   e.g. after a crash), then switches to new ones (`>`).
 * - Redis errors: logged (rate-limited) and retried with backoff from 0.5 s up to 30 s.
 *
 * Needs a dedicated Redis connection: `BLOCK` holds it for up to `blockMs`.
 */
export class DecisionConsumer {
  private running = false;
  private connected = false;
  private eventsTotal = 0;
  private lastEventAt: number | null = null;
  private errors = 0;
  private loop: Promise<void> | undefined;
  private lastLogged = 0;

  constructor(
    private readonly redis: Redis,
    private readonly store: StatsStore,
    private readonly options: ConsumerOptions,
  ) {}

  start(): void {
    if (this.running) return;
    this.running = true;
    this.loop = this.run();
  }

  async stop(): Promise<void> {
    this.running = false;
    this.redis.disconnect(); // interrupts a pending BLOCK
    await this.loop;
  }

  status(): ConsumerStatus {
    return {
      running: this.running,
      connected: this.connected,
      eventsTotal: this.eventsTotal,
      lastEventAt: this.lastEventAt,
      errors: this.errors,
    };
  }

  private async run(): Promise<void> {
    const { streamKey, group, consumer } = this.options;
    const batch = this.options.batchSize ?? 1_000;
    const block = this.options.blockMs ?? 1_000;
    let backoffMs = 500;
    let groupReady = false;
    let readPending = true;

    while (this.running) {
      try {
        if (!groupReady) {
          await this.ensureGroup();
          groupReady = true;
        }
        const reply = (readPending
          ? await this.redis.xreadgroup("GROUP", group, consumer, "COUNT", batch, "STREAMS", streamKey, "0")
          : await this.redis.xreadgroup("GROUP", group, consumer, "COUNT", batch, "BLOCK", block, "STREAMS", streamKey, ">")
        ) as StreamReply;
        this.connected = true;
        backoffMs = 500;

        const entries = reply?.[0]?.[1] ?? [];
        if (readPending && entries.length === 0) {
          readPending = false; // caught up on our own backlog
          continue;
        }
        if (entries.length === 0) continue;

        for (const [, fields] of entries) {
          const event = parseEntry(fields);
          if (event) {
            this.store.add(event);
            this.eventsTotal++;
          }
        }
        this.lastEventAt = Date.now();
        await this.redis.xack(streamKey, group, ...entries.map(([id]) => id));
      } catch (error) {
        if (!this.running) break;
        this.connected = false;
        this.errors++;
        const message = error instanceof Error ? error.message : String(error);
        if (message.includes("NOGROUP")) groupReady = false; // stream or group was deleted
        this.logRateLimited(`decisions stream unavailable (${message}); retrying in ${backoffMs} ms`);
        await sleep(backoffMs);
        backoffMs = Math.min(backoffMs * 2, 30_000);
      }
    }
  }

  private async ensureGroup(): Promise<void> {
    try {
      await this.redis.xgroup("CREATE", this.options.streamKey, this.options.group, "$", "MKSTREAM");
    } catch (error) {
      if (!(error instanceof Error && error.message.includes("BUSYGROUP"))) throw error;
    }
  }

  private logRateLimited(message: string): void {
    const now = Date.now();
    if (now - this.lastLogged < 10_000) return;
    this.lastLogged = now;
    (this.options.log ?? console.warn)(`[aggregator] ${message}`);
  }
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}
