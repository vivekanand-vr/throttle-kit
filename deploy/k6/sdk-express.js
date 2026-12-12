// End to end through the Node SDK: k6 -> Express app (throttle middleware) -> limiter -> Redis.
// Start examples/express-demo first (THROTTLEKIT_URL / THROTTLEKIT_KEY / THROTTLEKIT_RULE), then:
//   k6 run -e APP_URL=http://localhost:3002 -e RATE=2000 deploy/k6/sdk-express.js
// 200 and 429 are both correct answers; anything else is a failure.
import http from "k6/http";
import { check } from "k6";
import { Counter } from "k6/metrics";

const APP_URL = __ENV.APP_URL || "http://localhost:3002";
const limited = new Counter("responses_429");

export const options = {
  scenarios: {
    sdk: {
      executor: "constant-arrival-rate",
      rate: Number(__ENV.RATE || 2000),
      timeUnit: "1s",
      duration: __ENV.DURATION || "60s",
      preAllocatedVUs: 200,
      maxVUs: 1000,
    },
  },
};

export default function () {
  const key = `key_${Math.floor(Math.random() * 50000)}`;
  const res = http.get(`${APP_URL}/orders`, {
    headers: { "x-api-key": key },
    responseCallback: http.expectedStatuses(200, 429),
  });
  if (res.status === 429) limited.add(1);
  check(res, { "200 or 429": (r) => r.status === 200 || r.status === 429 });
}
