import { Pool } from "undici";
import type { CheckInput, ClientOptions, Decision } from "./types.js";

export const DEFAULT_TIMEOUT_MS = 50;

/** Framework-agnostic client for POST /v1/check. */
export class ThrottleKitClient {
  readonly timeoutMs: number;
  private readonly pool: Pool;

  constructor(private readonly options: ClientOptions) {
    if (!options.baseUrl) throw new Error("ThrottleKitClient: baseUrl is required");
    if (!options.apiKey) throw new Error("ThrottleKitClient: apiKey is required");
    this.timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
    this.pool = new Pool(options.baseUrl, { connections: 64, pipelining: 1 });
  }

  /**
   * TODO(Phase 5): POST /v1/check through `this.pool` with Authorization: Bearer <apiKey>,
   * abort after `timeoutMs`, and map non-2xx to a ThrottleKitError.
   */
  async check(_input: CheckInput): Promise<Decision> {
    throw new Error("ThrottleKitClient.check is implemented in Phase 5");
  }

  async close(): Promise<void> {
    await this.pool.close();
  }
}
