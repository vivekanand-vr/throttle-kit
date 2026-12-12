// Mixed traffic for demos: many well-behaved callers, a few abusive ones, and a login burst.
// Shows allowed vs throttled and "top throttled clients" on the dashboard.
//   k6 run -e BASE_URL=http://localhost:8080 -e API_KEY=<CHECK key> deploy/k6/demo-mixed.js
// Rules expected: "public-api" (e.g. TOKEN_BUCKET 100/60s) and "login" (e.g. SLIDING_WINDOW 10/60s).
import http from "k6/http";
import { check } from "k6";
import { BASE_URL, headers } from "./lib.js";

const RATE = Number(__ENV.RATE || 1500);

export const options = {
  scenarios: {
    normal: { executor: "constant-arrival-rate", rate: RATE, timeUnit: "1s", duration: __ENV.DURATION || "4m",
              preAllocatedVUs: 100, maxVUs: 400, exec: "normal" },
    bots: { executor: "constant-arrival-rate", rate: Math.round(RATE / 5), timeUnit: "1s", duration: __ENV.DURATION || "4m",
            preAllocatedVUs: 30, maxVUs: 100, exec: "bots" },
    logins: { executor: "ramping-arrival-rate", startRate: 20, timeUnit: "1s", preAllocatedVUs: 20, maxVUs: 100,
              stages: [{ target: 20, duration: "1m" }, { target: 300, duration: "30s" }, { target: 20, duration: "2m30s" }],
              exec: "logins" },
  },
  thresholds: { http_req_failed: ["rate<0.01"] },
};

function decide(ruleId, identity) {
  const res = http.post(`${BASE_URL}/v1/check`, JSON.stringify({ ruleId, identity }), { headers });
  check(res, { "decision made": (r) => r.status === 200 });
}

export function normal() {
  decide("public-api", `key_${Math.floor(Math.random() * 2000)}`);
}

export function bots() {
  decide("public-api", ["bot_scraper_1", "bot_scraper_2", "203.0.113.9"][Math.floor(Math.random() * 3)]);
}

export function logins() {
  decide("login", `user_${Math.floor(Math.random() * 40)}`);
}
