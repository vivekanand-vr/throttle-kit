import { Rate } from "k6/metrics";

export const BASE_URL = __ENV.BASE_URL || "http://localhost:8080";
export const API_KEY = __ENV.API_KEY || "tk_dev_check_change_me";
export const RULE_ID = __ENV.RULE_ID || "public-api-default";

export const headers = {
  "Content-Type": "application/json",
  Authorization: `Bearer ${API_KEY}`,
};

export function checkBody(identity, ruleId = RULE_ID, cost = 1) {
  return JSON.stringify({ ruleId, identity, cost });
}

// A 200 can still be a degraded (fail-open/closed or local fallback) decision: count those
// separately, or a run where Redis was bypassed looks like a fast, healthy run.
export const degraded = new Rate("decisions_degraded");

export function recordDecision(res) {
  const ok = res.status === 200;
  if (ok) degraded.add(res.json("degraded") === true);
  return ok;
}
