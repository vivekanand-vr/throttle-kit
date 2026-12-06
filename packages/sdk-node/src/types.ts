import type { CheckResponse } from "@throttlekit/contracts";
import type { Request, Response } from "express";

export type Decision = CheckResponse;

/** What to do when ThrottleKit itself can't be reached. See docs/PRODUCT.md §12.1. */
export type OnError = "fail-open" | "fail-closed";

export interface ClientOptions {
  /** ThrottleKit base URL, e.g. http://localhost:8080 */
  baseUrl: string;
  /** Service key with CHECK scope. */
  apiKey: string;
  /** Per-check timeout in ms. Default 50. */
  timeoutMs?: number;
}

export interface CheckInput {
  ruleId: string;
  identity: string;
  cost?: number;
  attributes?: { tier?: string };
}

export interface ThrottleOptions extends ClientOptions {
  ruleId: string | ((req: Request) => string);
  /** Default: req.ip */
  identify?: (req: Request) => string | undefined;
  cost?: number | ((req: Request) => number);
  attributes?: (req: Request) => { tier?: string } | undefined;
  /** Default "fail-open". */
  onError?: OnError;
  /** Set X-RateLimit-* headers. Default true. */
  headers?: boolean;
  /** Custom response when blocked. Default: 429 JSON. */
  onBlocked?: (req: Request, res: Response, decision: Decision) => void;
}
