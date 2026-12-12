// Full demo traffic for docs/DEMO.md: five rules, ordinary callers, a few abusive ones, and a login burst.
// Needs the rules created by deploy/demo/seed.sh. Roughly 1,100 checks/s; about 15% get throttled.
//   k6 run -e BASE_URL=http://localhost:8080 -e API_KEY=$(cat deploy/demo/.check-key) deploy/k6/demo-full.js
//   (-e DURATION=10m for a longer run)
import http from "k6/http";

const BASE = __ENV.BASE_URL || "http://localhost:8080";
const headers = { "Content-Type": "application/json", Authorization: `Bearer ${__ENV.API_KEY}` };
const DURATION = __ENV.DURATION || "4m";

function scenario(rate, exec, vus) {
  return { executor: "constant-arrival-rate", rate, timeUnit: "1s", duration: DURATION, preAllocatedVUs: vus, maxVUs: vus * 3, exec };
}

export const options = {
  scenarios: {
    api: scenario(700, "api", 60),
    bots: scenario(120, "bots", 20),
    uploads: scenario(90, "uploads", 20),
    search: scenario(160, "search", 30),
    payments: scenario(45, "payments", 10),
    logins: {
      executor: "ramping-arrival-rate", startRate: 15, timeUnit: "1s", preAllocatedVUs: 20, maxVUs: 80, exec: "logins",
      stages: [{ target: 15, duration: "50s" }, { target: 220, duration: "20s" }, { target: 15, duration: "2m50s" }],
    },
  },
};

function check(ruleId, identity, extra = {}) {
  http.post(`${BASE}/v1/check`, JSON.stringify({ ruleId, identity, ...extra }), { headers });
}
const pick = (n) => Math.floor(Math.random() * n);

export function api() {
  const enterprise = Math.random() < 0.05;
  check("public-api", `key_${pick(1500)}`, enterprise ? { attributes: { tier: "enterprise" } } : {});
}
export function bots() {
  check("public-api", ["bot_scraper_1", "bot_scraper_2", "203.0.113.9", "198.51.100.77"][pick(4)]);
}
export function uploads() { check("uploads", `user_${pick(300)}`); }
export function search() { check("search", `user_${pick(400)}`); }
export function payments() { check("payments-webhook", `provider_${pick(25)}`); }
export function logins() { check("login", `10.0.${pick(4)}.${pick(60)}`); }
