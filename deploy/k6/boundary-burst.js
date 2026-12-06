// Boundary-burst attack: one identity fires a full limit just before and just after a window edge.
// Against FIXED_WINDOW ~2x the limit gets through; SLIDING_WINDOW blocks it. docs/PRODUCT.md §9.3.
//   k6 run -e RULE_ID=demo-fixed deploy/k6/boundary-burst.js
import http from "k6/http";
import { sleep } from "k6";
import { Counter } from "k6/metrics";
import { BASE_URL, RULE_ID, checkBody, headers } from "./lib.js";

const allowed = new Counter("decisions_allowed");
const blocked = new Counter("decisions_blocked");

const LIMIT = Number(__ENV.LIMIT || 100);
const WINDOW_S = Number(__ENV.WINDOW_S || 60);

export const options = { vus: 1, iterations: 1 };

function burst(n) {
  for (let i = 0; i < n; i++) {
    const res = http.post(`${BASE_URL}/v1/check`, checkBody("attacker-1", RULE_ID), { headers });
    if (res.status === 200 && res.json("allowed")) allowed.add(1);
    else blocked.add(1);
  }
}

export default function () {
  // Wait until ~1s before the next window boundary (windows align to epoch multiples).
  const nowS = Date.now() / 1000;
  const toEdge = WINDOW_S - (nowS % WINDOW_S);
  sleep(Math.max(0, toEdge - 1));
  burst(LIMIT);  // just before the edge
  sleep(1.2);
  burst(LIMIT);  // just after the edge
}
