// Spike: ramp from 1k to 30k req/s and back.  k6 run deploy/k6/spike.js
import http from "k6/http";
import { check } from "k6";
import { BASE_URL, checkBody, headers, recordDecision } from "./lib.js";

export const options = {
  scenarios: {
    spike: {
      executor: "ramping-arrival-rate",
      startRate: 1000,
      timeUnit: "1s",
      preAllocatedVUs: 500,
      maxVUs: 3000,
      stages: [
        { target: 1000, duration: "30s" },
        { target: 30000, duration: "10s" },
        { target: 30000, duration: "30s" },
        { target: 1000, duration: "10s" },
      ],
    },
  },
};

export default function () {
  const id = `key_${Math.floor(Math.random() * 50000)}`;
  const res = http.post(`${BASE_URL}/v1/check`, checkBody(id), { headers });
  check(res, { "status 200": (r) => recordDecision(r) });
}
