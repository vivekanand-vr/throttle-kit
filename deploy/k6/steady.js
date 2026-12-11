// Steady load: 10k decisions/s across 50k identities.  k6 run deploy/k6/steady.js
import http from "k6/http";
import { check } from "k6";
import { BASE_URL, checkBody, headers, recordDecision } from "./lib.js";

export const options = {
  scenarios: {
    steady: {
      executor: "constant-arrival-rate",
      rate: Number(__ENV.RATE || 10000),
      timeUnit: "1s",
      duration: __ENV.DURATION || "2m",
      preAllocatedVUs: 200,
      maxVUs: 1000,
    },
  },
  thresholds: { http_req_duration: ["p(99)<10"], http_req_failed: ["rate<0.001"], decisions_degraded: ["rate<0.001"] },
};

export default function () {
  const id = `key_${Math.floor(Math.random() * 50000)}`;
  const res = http.post(`${BASE_URL}/v1/check`, checkBody(id), { headers });
  check(res, { "status 200": (r) => recordDecision(r) });
}
