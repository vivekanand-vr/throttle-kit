/**
 * Reads the `decisions` Redis Stream with a consumer group (XREADGROUP + XACK)
 * and feeds each entry to the stats store. Implemented in Phase 7 (docs/PRODUCT.md §20).
 */
export interface DecisionEvent {
  rule: string;
  identity: string;
  allowed: boolean;
  remaining: number;
  cost: number;
  latencyUs: number;
  node: string;
  ts: number;
}
