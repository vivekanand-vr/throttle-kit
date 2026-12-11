import { createServer, type Server, type ServerResponse } from "node:http";
import { parseDuration } from "../config.js";
import type { ConsumerStatus } from "../consumer/decision-consumer.js";
import type { StatsStore } from "../stats/stats-store.js";

export interface ServerDeps {
  store: StatsStore;
  consumerStatus: () => ConsumerStatus;
  /** Entries not yet delivered to the group (XINFO GROUPS "lag"), refreshed in the background. */
  lag: () => number | null;
  tickIntervalMs?: number;
}

const DEFAULT_WINDOW = 15 * 60;

/**
 * HTTP API (docs/PRODUCT.md §11.4): stats for the dashboard, a live SSE feed, and Prometheus metrics.
 * No auth: it's meant to sit on the internal network behind the dashboard's server-side proxy.
 */
export function buildServer(deps: ServerDeps): Server {
  const streams = new Set<ServerResponse>();
  const tickMs = deps.tickIntervalMs ?? 1_000;

  const ticker = setInterval(() => {
    if (streams.size === 0) return;
    const frame = `event: tick\ndata: ${JSON.stringify(deps.store.tick())}\n\n`;
    for (const res of streams) res.write(frame);
  }, tickMs);
  const heartbeat = setInterval(() => {
    for (const res of streams) res.write(": keep-alive\n\n");
  }, 15_000);

  const server = createServer((req, res) => {
    const url = new URL(req.url ?? "/", "http://localhost");
    if (req.method !== "GET") return sendJson(res, 405, { error: "method_not_allowed", message: "GET only" });

    switch (url.pathname) {
      case "/health": {
        const consumer = deps.consumerStatus();
        return sendJson(res, 200, { status: consumer.connected ? "ok" : "degraded", consumer, lag: deps.lag() });
      }
      case "/stats/summary":
        return sendJson(res, 200, deps.store.summary(parseDuration(url.searchParams.get("window"), DEFAULT_WINDOW)));
      case "/stats/timeseries":
        return sendJson(res, 200, deps.store.timeseries(
          parseDuration(url.searchParams.get("window"), DEFAULT_WINDOW),
          parseDuration(url.searchParams.get("step"), 5),
        ));
      case "/stats/top-throttled": {
        const limit = Math.min(100, Math.max(1, Number(url.searchParams.get("limit") ?? 10) || 10));
        return sendJson(res, 200, deps.store.topThrottled(
          limit,
          parseDuration(url.searchParams.get("window"), DEFAULT_WINDOW),
          url.searchParams.get("ruleId") ?? undefined,
        ));
      }
      case "/stream": {
        res.writeHead(200, {
          "content-type": "text/event-stream",
          "cache-control": "no-cache, no-transform",
          connection: "keep-alive",
        });
        res.write("retry: 2000\n\n");
        streams.add(res);
        req.on("close", () => streams.delete(res));
        return;
      }
      case "/metrics": {
        res.writeHead(200, { "content-type": "text/plain; version=0.0.4" });
        res.end(metrics(deps));
        return;
      }
      default:
        return sendJson(res, 404, { error: "not_found", message: `No route for ${req.method} ${url.pathname}` });
    }
  });

  server.on("close", () => {
    clearInterval(ticker);
    clearInterval(heartbeat);
    for (const res of streams) res.end();
    streams.clear();
  });
  return server;
}

function metrics(deps: ServerDeps): string {
  const c = deps.consumerStatus();
  const lag = deps.lag();
  return [
    "# HELP throttlekit_aggregator_events_total Decision events consumed from the stream.",
    "# TYPE throttlekit_aggregator_events_total counter",
    `throttlekit_aggregator_events_total ${c.eventsTotal}`,
    "# HELP throttlekit_aggregator_errors_total Errors reading the stream.",
    "# TYPE throttlekit_aggregator_errors_total counter",
    `throttlekit_aggregator_errors_total ${c.errors}`,
    "# HELP throttlekit_aggregator_connected 1 if the last stream read succeeded.",
    "# TYPE throttlekit_aggregator_connected gauge",
    `throttlekit_aggregator_connected ${c.connected ? 1 : 0}`,
    "# HELP throttlekit_aggregator_lag_entries Stream entries not yet delivered to the consumer group.",
    "# TYPE throttlekit_aggregator_lag_entries gauge",
    `throttlekit_aggregator_lag_entries ${lag ?? "NaN"}`,
    "",
  ].join("\n");
}

function sendJson(res: ServerResponse, status: number, body: unknown): void {
  res.writeHead(status, { "content-type": "application/json" });
  res.end(JSON.stringify(body));
}
