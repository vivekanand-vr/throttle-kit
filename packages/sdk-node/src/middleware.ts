import type { NextFunction, Request, RequestHandler, Response } from "express";
import { ThrottleKitClient } from "./client.js";
import type { ThrottleOptions } from "./types.js";

/** Resolved options with defaults applied. Exported for tests. */
export function resolveOptions(options: ThrottleOptions) {
  return {
    ...options,
    identify: options.identify ?? ((req: Request) => req.ip),
    cost: options.cost ?? 1,
    onError: options.onError ?? "fail-open",
    headers: options.headers ?? true,
  } as const;
}

/**
 * Express middleware. See docs/PRODUCT.md §12.2.
 *
 * TODO(Phase 5): call client.check(), set X-RateLimit-* headers, send 429 when blocked,
 * and apply `onError` (fail-open → next(), fail-closed → 503) on timeout/network errors.
 * Until then it lets every request through.
 */
export function throttle(options: ThrottleOptions): RequestHandler {
  const resolved = resolveOptions(options);
  const client = new ThrottleKitClient(resolved);
  void client;

  return (_req: Request, _res: Response, next: NextFunction) => {
    next();
  };
}
