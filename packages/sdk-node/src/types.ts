import type { CheckResponse } from "@throttlekit/contracts";
import type { Request, Response } from "express";
import type { ThrottleKitClient } from "./client.js";
import type { ThrottleKitError } from "./errors.js";

/** One decision from ThrottleKit (POST /v1/check). `resetAt` is Unix seconds. */
export type Decision = CheckResponse;

/** What to do when ThrottleKit itself can't be reached or answers with an error (docs/PRODUCT.md §12.1). */
export type OnError = "fail-open" | "fail-closed";

export interface ClientOptions {
  /** ThrottleKit base URL, e.g. `http://localhost:8080`. A path prefix (`https://gw/limiter`) is kept. */
  baseUrl: string;
  /** Service key with CHECK scope. */
  apiKey: string;
  /** Per-check timeout in ms. Default 50. */
  timeoutMs?: number;
  /** Max keep-alive connections to ThrottleKit. Default 64. */
  connections?: number;
}

export interface CheckInput {
  ruleId: string;
  /** Sent as-is. The Express middleware normalises identities for you; see `normalizeIdentity`. */
  identity: string;
  /** Units this request uses, 1-1000. Default 1. */
  cost?: number;
  attributes?: { tier?: string };
}

export interface ThrottleOptions {
  /** Rule to apply, or a function picking one per request. */
  ruleId: string | ((req: Request) => string);
  /** How to identify the caller. Default: `req.ip`. Missing identities share the bucket `"unknown"`. */
  identify?: (req: Request) => string | undefined;
  /** Units per request (1-1000), or a function. Default 1. */
  cost?: number | ((req: Request) => number);
  /** Extra facts used to match overrides, e.g. `(req) => ({ tier: req.user?.plan })`. */
  attributes?: (req: Request) => { tier?: string } | undefined;
  /** When ThrottleKit is unreachable, slow or misconfigured. Default `"fail-open"`. */
  onError?: OnError;
  /** Set `X-RateLimit-Limit`, `-Remaining` and `-Reset` on every response. Default true. */
  headers?: boolean;
  /** Custom response for blocked requests. Default: 429 JSON with `Retry-After`. */
  onBlocked?: (req: Request, res: Response, decision: Decision) => void;
  /** Called when ThrottleKit couldn't decide. Default: `console.warn`, at most once every 10 s. */
  onLimiterError?: (error: ThrottleKitError, req: Request) => void;
  /** Skip rate limiting for some requests, e.g. health checks. */
  skip?: (req: Request) => boolean;
}

/** Either connection settings (the middleware creates its own client) or a shared client. */
export type ThrottleMiddlewareOptions = ThrottleOptions & (ClientOptions | { client: ThrottleKitClient });
