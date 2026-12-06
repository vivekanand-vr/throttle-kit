import { createServer, type Server, type ServerResponse } from "node:http";
import { emptySummary } from "../stats/stats-store.js";

/**
 * HTTP API: /health now; /stats/summary, /stats/timeseries, /stats/top-throttled and
 * /stream (SSE) arrive in Phase 7 (docs/PRODUCT.md §11.4).
 */
export function buildServer(): Server {
  return createServer((req, res) => {
    const url = new URL(req.url ?? "/", "http://localhost");

    if (req.method === "GET" && url.pathname === "/health") {
      return sendJson(res, 200, { status: "ok" });
    }
    if (req.method === "GET" && url.pathname === "/stats/summary") {
      return sendJson(res, 200, emptySummary());
    }
    return sendJson(res, 404, { error: "not_found", message: `No route for ${req.method} ${url.pathname}` });
  });
}

function sendJson(res: ServerResponse, status: number, body: unknown): void {
  res.writeHead(status, { "content-type": "application/json" });
  res.end(JSON.stringify(body));
}
