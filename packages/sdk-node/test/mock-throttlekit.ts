import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";

export interface RecordedRequest {
  method: string;
  url: string;
  headers: IncomingMessage["headers"];
  body: Record<string, unknown>;
}

export type Reply = { status: number; body?: unknown; delayMs?: number };

/** A fake ThrottleKit: records every request and answers with whatever `respond` returns. */
export class MockThrottleKit {
  readonly requests: RecordedRequest[] = [];
  connections = 0;
  respond: (req: RecordedRequest) => Reply = () => ({ status: 200, body: decision() });

  private server: Server = createServer((req, res) => void this.handle(req, res));

  async start(): Promise<string> {
    this.server.on("connection", () => this.connections++);
    await new Promise<void>((resolve) => this.server.listen(0, "127.0.0.1", resolve));
    return `http://127.0.0.1:${(this.server.address() as AddressInfo).port}`;
  }

  async stop(): Promise<void> {
    this.server.closeAllConnections();
    await new Promise<void>((resolve) => this.server.close(() => resolve()));
  }

  private async handle(req: IncomingMessage, res: ServerResponse): Promise<void> {
    let text = "";
    for await (const chunk of req) text += chunk;
    const recorded: RecordedRequest = {
      method: req.method ?? "",
      url: req.url ?? "",
      headers: req.headers,
      body: text ? (JSON.parse(text) as Record<string, unknown>) : {},
    };
    this.requests.push(recorded);
    const reply = this.respond(recorded);
    if (reply.delayMs) await new Promise((r) => setTimeout(r, reply.delayMs));
    if (res.destroyed) return;
    res.writeHead(reply.status, { "content-type": "application/json" });
    res.end(reply.body === undefined ? "" : JSON.stringify(reply.body));
  }
}

export function decision(overrides: Partial<Record<string, unknown>> = {}) {
  return {
    allowed: true,
    limit: 100,
    remaining: 99,
    resetAt: 1_764_932_460,
    retryAfterMs: 0,
    ruleVersion: 7,
    degraded: false,
    ...overrides,
  };
}

export function apiError(error: string, message = error, requestId = "req-123") {
  return { error, message, requestId };
}
