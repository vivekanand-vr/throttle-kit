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
