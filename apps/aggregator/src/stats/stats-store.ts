/**
 * In-memory rolling stats: per-second buckets (ring buffer, RETENTION_MINUTES long)
 * and top-K throttled identities per rule. Implemented in Phase 7.
 */
export interface Summary {
  allowedPerSec: number;
  blockedPerSec: number;
  p50Ms: number;
  p99Ms: number;
}

export function emptySummary(): Summary {
  return { allowedPerSec: 0, blockedPerSec: 0, p50Ms: 0, p99Ms: 0 };
}
