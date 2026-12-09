import express from "express";
import { throttle } from "@yourscope/throttlekit-node";

const port = Number(process.env.EXPRESS_DEMO_PORT ?? 3002);
const app = express();

// The one line that adds rate limiting.
const limiter = throttle({
  baseUrl: process.env.THROTTLEKIT_URL ?? "http://localhost:8080",
  apiKey: process.env.THROTTLEKIT_KEY ?? "tk_dev_check_change_me",
  ruleId: process.env.THROTTLEKIT_RULE ?? "public-api-default",
  identify: (req) => req.header("x-api-key") ?? req.ip,
  onError: "fail-open",
  skip: (req) => req.path === "/health",
});
app.use(limiter);

app.get("/health", (_req, res) => {
  res.json({ status: "ok" });
});

app.get("/orders", (_req, res) => {
  res.json({ ok: true, remaining: res.locals.rateLimit?.remaining });
});

const server = app.listen(port, () => {
  console.log(`[express-demo] http://localhost:${port}/orders (rule: ${process.env.THROTTLEKIT_RULE ?? "public-api-default"})`);
});

for (const signal of ["SIGINT", "SIGTERM"] as const) {
  process.on(signal, () => {
    server.close(() => void limiter.client.close().then(() => process.exit(0)));
  });
}
