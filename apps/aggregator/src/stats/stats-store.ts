import type { DecisionEvent } from "../events.js";
import { SpaceSaving } from "./space-saving.js";

/** Upper bounds (µs) of the latency histogram buckets; the last one catches everything slower. */
export const LATENCY_BOUNDS_US = [100, 250, 500, 1_000, 2_000, 5_000, 10_000, 25_000, 50_000, 100_000, Infinity];
const TOP_CAPACITY_PER_RULE_MINUTE = 1_000;

interface RuleCounts {
  allowed: number;
  blocked: number;
}

interface SecondBucket {
  second: number;
  allowed: number;
  blocked: number;
  degraded: number;
  latency: number[];
  rules: Map<string, RuleCounts>;
}

interface MinuteBucket {
  minute: number;
  /** rule → heavy hitters of blocked identities */
  blocked: Map<string, SpaceSaving>;
}

export interface Summary {
  windowSeconds: number;
  allowedPerSec: number;
  blockedPerSec: number;
  degradedPerSec: number;
  total: number;
  p50Ms: number;
  p99Ms: number;
}

export interface TimeseriesPoint {
  /** Start of the step, Unix seconds. */
  ts: number;
  allowedPerSec: number;
  blockedPerSec: number;
}

export interface TopThrottled {
  identity: string;
  rule: string;
  blocked: number;
  /** Share of all blocked requests in the window (of the rule, if filtered by rule). */
  share: number;
}

export interface Tick {
  ts: number;
  allowed: number;
  blocked: number;
  degraded: number;
  p50Ms: number;
  p99Ms: number;
  byRule: Record<string, RuleCounts>;
}

/**
 * Rolling statistics over the last `retentionSeconds` (15 min by default), all in memory:
 * a ring of per-second buckets (counts, latency histogram, per-rule counts) and a ring of per-minute
 * heavy-hitter sketches for "top throttled". Memory is bounded by retention × rules, not by traffic.
 */
export class StatsStore {
  private readonly seconds: (SecondBucket | undefined)[];
  private readonly minutes: (MinuteBucket | undefined)[];
  private eventsTotal = 0;

  constructor(
    private readonly retentionSeconds = 900,
    private readonly now: () => number = Date.now,
  ) {
    this.seconds = new Array(retentionSeconds);
    this.minutes = new Array(Math.ceil(retentionSeconds / 60) + 1);
  }

  get totalEvents(): number {
    return this.eventsTotal;
  }

  add(event: DecisionEvent): void {
    const nowSecond = Math.floor(this.now() / 1000);
    // Clamp small clock differences between limiter nodes and this process; drop anything too old.
    const second = Math.min(Math.floor(event.ts / 1000), nowSecond);
    if (second <= nowSecond - this.retentionSeconds) return;
    this.eventsTotal++;

    const bucket = this.secondBucket(second);
    if (event.allowed) bucket.allowed++;
    else bucket.blocked++;
    if (event.degraded) bucket.degraded++;
    bucket.latency[latencyBucket(event.latencyUs)]!++;
    const rule = bucket.rules.get(event.rule) ?? { allowed: 0, blocked: 0 };
    if (event.allowed) rule.allowed++;
    else rule.blocked++;
    bucket.rules.set(event.rule, rule);

    if (!event.allowed) {
      const minute = this.minuteBucket(Math.floor(second / 60));
      let sketch = minute.blocked.get(event.rule);
      if (!sketch) {
        sketch = new SpaceSaving(TOP_CAPACITY_PER_RULE_MINUTE);
        minute.blocked.set(event.rule, sketch);
      }
      sketch.add(event.identity);
    }
  }

  summary(windowSeconds: number): Summary {
    const window = this.clampWindow(windowSeconds);
    let allowed = 0;
    let blocked = 0;
    let degraded = 0;
    const latency = new Array<number>(LATENCY_BOUNDS_US.length).fill(0);
    for (const b of this.recent(window)) {
      allowed += b.allowed;
      blocked += b.blocked;
      degraded += b.degraded;
      b.latency.forEach((n, i) => (latency[i]! += n));
    }
    return {
      windowSeconds: window,
      allowedPerSec: round(allowed / window),
      blockedPerSec: round(blocked / window),
      degradedPerSec: round(degraded / window),
      total: allowed + blocked,
      p50Ms: percentileMs(latency, 0.5),
      p99Ms: percentileMs(latency, 0.99),
    };
  }

  timeseries(windowSeconds: number, stepSeconds: number): TimeseriesPoint[] {
    const window = this.clampWindow(windowSeconds);
    const step = Math.max(1, Math.min(stepSeconds, window));
    const last = this.lastCompleteSecond();
    const first = last - window + 1;
    const points: TimeseriesPoint[] = [];
    for (let start = first; start <= last; start += step) {
      let allowed = 0;
      let blocked = 0;
      const end = Math.min(start + step - 1, last);
      for (let s = start; s <= end; s++) {
        const b = this.bucketAt(s);
        if (b) {
          allowed += b.allowed;
          blocked += b.blocked;
        }
      }
      const span = end - start + 1;
      points.push({ ts: start, allowedPerSec: round(allowed / span), blockedPerSec: round(blocked / span) });
    }
    return points;
  }

  topThrottled(limit: number, windowSeconds: number, rule?: string): TopThrottled[] {
    const window = this.clampWindow(windowSeconds);
    const nowMinute = Math.floor(this.now() / 60_000);
    const firstMinute = Math.floor((Math.floor(this.now() / 1000) - window + 1) / 60);
    const merged = new Map<string, { identity: string; rule: string; blocked: number }>();
    for (let m = firstMinute; m <= nowMinute; m++) {
      const minute = this.minutes[mod(m, this.minutes.length)];
      if (!minute || minute.minute !== m) continue;
      for (const [ruleName, sketch] of minute.blocked) {
        if (rule && ruleName !== rule) continue;
        for (const [identity, count] of sketch.entries()) {
          const key = `${ruleName}\u0000${identity}`;
          const entry = merged.get(key) ?? { identity, rule: ruleName, blocked: 0 };
          entry.blocked += count;
          merged.set(key, entry);
        }
      }
    }
    let totalBlocked = 0;
    for (const b of this.recent(window)) {
      if (!rule) totalBlocked += b.blocked;
      else totalBlocked += b.rules.get(rule)?.blocked ?? 0;
    }
    return [...merged.values()]
      .sort((a, b) => b.blocked - a.blocked)
      .slice(0, limit)
      .map((e) => ({ ...e, share: totalBlocked > 0 ? round(Math.min(1, e.blocked / totalBlocked)) : 0 }));
  }

  /** The most recent complete second, for the live SSE feed. */
  tick(): Tick {
    const second = this.lastCompleteSecond();
    const b = this.bucketAt(second);
    const byRule: Record<string, RuleCounts> = {};
    if (b) for (const [rule, counts] of b.rules) byRule[rule] = { ...counts };
    return {
      ts: second,
      allowed: b?.allowed ?? 0,
      blocked: b?.blocked ?? 0,
      degraded: b?.degraded ?? 0,
      p50Ms: b ? percentileMs(b.latency, 0.5) : 0,
      p99Ms: b ? percentileMs(b.latency, 0.99) : 0,
      byRule,
    };
  }

  private lastCompleteSecond(): number {
    return Math.floor(this.now() / 1000) - 1;
  }

  private clampWindow(windowSeconds: number): number {
    return Math.max(1, Math.min(Math.floor(windowSeconds), this.retentionSeconds));
  }

  /** Buckets of the last `window` complete seconds that have data. */
  private *recent(window: number): Generator<SecondBucket> {
    const last = this.lastCompleteSecond();
    for (let s = last - window + 1; s <= last; s++) {
      const b = this.bucketAt(s);
      if (b) yield b;
    }
  }

  private bucketAt(second: number): SecondBucket | undefined {
    const b = this.seconds[mod(second, this.seconds.length)];
    return b && b.second === second ? b : undefined;
  }

  private secondBucket(second: number): SecondBucket {
    const index = mod(second, this.seconds.length);
    let b = this.seconds[index];
    if (!b || b.second !== second) {
      b = { second, allowed: 0, blocked: 0, degraded: 0, latency: new Array(LATENCY_BOUNDS_US.length).fill(0), rules: new Map() };
      this.seconds[index] = b;
    }
    return b;
  }

  private minuteBucket(minute: number): MinuteBucket {
    const index = mod(minute, this.minutes.length);
    let b = this.minutes[index];
    if (!b || b.minute !== minute) {
      b = { minute, blocked: new Map() };
      this.minutes[index] = b;
    }
    return b;
  }
}

function latencyBucket(us: number): number {
  const i = LATENCY_BOUNDS_US.findIndex((bound) => us <= bound);
  return i === -1 ? LATENCY_BOUNDS_US.length - 1 : i;
}

/** Upper bound of the bucket holding the q-quantile, in ms (so it's an upper estimate). */
export function percentileMs(histogram: number[], q: number): number {
  const total = histogram.reduce((a, b) => a + b, 0);
  if (total === 0) return 0;
  const target = Math.ceil(q * total);
  let cumulative = 0;
  for (let i = 0; i < histogram.length; i++) {
    cumulative += histogram[i]!;
    if (cumulative >= target) {
      const bound = LATENCY_BOUNDS_US[i]!;
      return bound === Infinity ? 200 : bound / 1000;
    }
  }
  return 0;
}

function mod(n: number, m: number): number {
  return ((n % m) + m) % m;
}

function round(n: number): number {
  return Math.round(n * 100) / 100;
}
