// Soak: moderate load for a long time to catch leaks.  k6 run -e DURATION=1h deploy/k6/soak.js
import http from "k6/http";
import { check } from "k6";
import { BASE_URL, checkBody, headers, recordDecision } from "./lib.js";

export const options = {
  scenarios: {
    soak: {
      executor: "constant-arrival-rate",
      rate: 3000,
      timeUnit: "1s",
      duration: __ENV.DURATION || "30m",
      preAllocatedVUs: 100,
      maxVUs: 500,
    },
  },
};

export default function () {
  const id = `key_${Math.floor(Math.random() * 200000)}`;
  const res = http.post(`${BASE_URL}/v1/check`, checkBody(id), { headers });
  check(res, { "status 200": (r) => recordDecision(r) });
}
