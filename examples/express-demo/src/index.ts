import express from "express";
import { throttle } from "@yourscope/throttlekit-node";

const app = express();
const port = Number(process.env.EXPRESS_DEMO_PORT ?? 3002);

app.use(
  throttle({
    baseUrl: process.env.THROTTLEKIT_URL ?? "http://localhost:8080",
    apiKey: process.env.THROTTLEKIT_KEY ?? "tk_dev_check_change_me",
    ruleId: "public-api-default",
    identify: (req) => req.header("x-api-key") ?? req.ip,
    onError: "fail-open",
  }),
);

app.get("/orders", (_req, res) => {
  res.json({ ok: true });
});

app.listen(port, () => {
  console.log(`[express-demo] http://localhost:${port}/orders`);
});
