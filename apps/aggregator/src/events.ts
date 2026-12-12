/** One decision as the limiter writes it to the `decisions` stream (DecisionEventPublisher). */
export interface DecisionEvent {
  rule: string;
  identity: string;
  allowed: boolean;
  remaining: number;
  cost: number;
  latencyUs: number;
  degraded: boolean;
  node: string;
  /** Epoch milliseconds, from the limiter node. */
  ts: number;
}

/** Turns a stream entry's flat `[field, value, field, value, ...]` list into an event; null if unusable. */
export function parseEntry(fields: string[]): DecisionEvent | null {
  const f: Record<string, string> = {};
  for (let i = 0; i + 1 < fields.length; i += 2) f[fields[i]!] = fields[i + 1]!;
  if (!f.rule || f.id === undefined || f.ok === undefined || !f.ts) return null;
  const ts = Number(f.ts);
  if (!Number.isFinite(ts)) return null;
  return {
    rule: f.rule,
    identity: f.id,
    allowed: f.ok === "1",
    remaining: Number(f.rem ?? 0),
    cost: Number(f.cost ?? 1),
    latencyUs: Number(f.lat_us ?? 0),
    degraded: f.deg === "1",
    node: f.node ?? "",
    ts,
  };
}
