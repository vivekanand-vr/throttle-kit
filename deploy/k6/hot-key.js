// Hot identity: every request is for the same identity, so every check hits one Redis key (one slot).
// Checks two things: latency when one key takes all the traffic, and that the limit still holds exactly.
//   k6 run -e RULE_ID=bench-tb -e RATE=5000 deploy/k6/hot-key.js
import http from "k6/http";
import { check } from "k6";
import { Counter } from "k6/metrics";
import { BASE_URL, checkBody, headers, recordDecision } from "./lib.js";

const allowed = new Counter("decisions_allowed");
const blocked = new Counter("decisions_blocked");
const IDENTITY = __ENV.IDENTITY || `hot-${Date.now()}`;

export const options = {
  scenarios: {
    hot: {
      executor: "constant-arrival-rate",
      rate: Number(__ENV.RATE || 5000),
      timeUnit: "1s",
      duration: __ENV.DURATION || "30s",
      preAllocatedVUs: 200,
      maxVUs: 1000,
    },
  },
};

export default function () {
  const res = http.post(`${BASE_URL}/v1/check`, checkBody(IDENTITY), { headers });
  if (check(res, { "status 200": (r) => recordDecision(r) })) {
    if (res.json("allowed")) allowed.add(1);
    else blocked.add(1);
  }
}
