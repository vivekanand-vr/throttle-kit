import { Pool } from "undici";
import type { CheckRequest } from "@throttlekit/contracts";
import { ThrottleKitError } from "./errors.js";
import type { CheckInput, ClientOptions, Decision } from "./types.js";

export const DEFAULT_TIMEOUT_MS = 50;
const DEFAULT_CONNECTIONS = 64;

/**
 * Framework-agnostic client for `POST /v1/check`.
 *
 * - Keep-alive connection pool (undici), so there's no TCP handshake per check.
 * - Hard timeout of `timeoutMs` covering the whole call.
 * - No retries: a retry doubles latency on your hot path, and its answer would be stale anyway.
 * - Throws {@link ThrottleKitError} when no decision could be made. A blocked request is *not* an error:
 *   it's a decision with `allowed: false`.
 *
 * Create one per process and share it; call {@link close} on shutdown.
 */
export class ThrottleKitClient {
  readonly timeoutMs: number;
  private readonly pool: Pool;
  private readonly checkPath: string;
  private readonly authorization: string;

  constructor(options: ClientOptions) {
    if (!options.baseUrl) throw new TypeError("ThrottleKitClient: baseUrl is required");
    if (!options.apiKey) throw new TypeError("ThrottleKitClient: apiKey is required");
    const url = new URL(options.baseUrl);
    this.timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
    if (!(this.timeoutMs > 0)) throw new TypeError("ThrottleKitClient: timeoutMs must be > 0");
    this.checkPath = `${url.pathname.replace(/\/+$/, "")}/v1/check`;
    this.authorization = `Bearer ${options.apiKey}`;
    this.pool = new Pool(url.origin, {
      connections: options.connections ?? DEFAULT_CONNECTIONS,
      keepAliveTimeout: 30_000,
    });
  }

  async check(input: CheckInput, options: { signal?: AbortSignal } = {}): Promise<Decision> {
    const body: CheckRequest = { ruleId: input.ruleId, identity: input.identity };
    if (input.cost !== undefined) body.cost = input.cost;
    if (input.attributes?.tier !== undefined) body.attributes = { tier: input.attributes.tier };

    const timeout = AbortSignal.timeout(this.timeoutMs);
    const signal = options.signal ? AbortSignal.any([timeout, options.signal]) : timeout;

    let status: number;
    let text: string;
    try {
      const response = await this.pool.request({
        method: "POST",
        path: this.checkPath,
        headers: { authorization: this.authorization, "content-type": "application/json", accept: "application/json" },
        body: JSON.stringify(body),
        signal,
      });
      status = response.statusCode;
      text = await response.body.text();
    } catch (error) {
      if (timeout.aborted) {
        throw new ThrottleKitError("timeout", `ThrottleKit did not answer within ${this.timeoutMs} ms`, { cause: error });
      }
      throw new ThrottleKitError("network", `Could not reach ThrottleKit: ${describe(error)}`, { cause: error });
    }

    const json = parse(text);
    if (status === 200) {
      if (!isDecision(json)) {
        throw new ThrottleKitError("invalid_response", "ThrottleKit returned 200 without a decision", { status });
      }
      return json;
    }
    const apiError = isApiError(json) ? json : undefined;
    throw new ThrottleKitError("http", `ThrottleKit answered ${status}${apiError ? `: ${apiError.message}` : ""}`, {
      status,
      code: apiError?.error,
      requestId: apiError?.requestId,
    });
  }

  /** Closes the keep-alive connections. */
  async close(): Promise<void> {
    await this.pool.close();
  }
}

function parse(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return undefined;
  }
}

function isDecision(value: unknown): value is Decision {
  if (typeof value !== "object" || value === null) return false;
  const d = value as Record<string, unknown>;
  return typeof d.allowed === "boolean" && typeof d.limit === "number" && typeof d.remaining === "number"
    && typeof d.resetAt === "number" && typeof d.retryAfterMs === "number";
}

function isApiError(value: unknown): value is { error: string; message: string; requestId?: string } {
  return typeof value === "object" && value !== null && typeof (value as { error?: unknown }).error === "string";
}

function describe(error: unknown): string {
  if (error instanceof Error) {
    const code = (error as { code?: string }).code;
    return code ? `${code} ${error.message}` : error.message;
  }
  return String(error);
}
