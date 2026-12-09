import type { NextFunction, Request, RequestHandler, Response } from "express";
import { ThrottleKitClient } from "./client.js";
import { ThrottleKitError } from "./errors.js";
import { normalizeIdentity } from "./identity.js";
import type { Decision, OnError, ThrottleMiddlewareOptions } from "./types.js";

const UNKNOWN_IDENTITY = "unknown";
const WARN_INTERVAL_MS = 10_000;

/** A middleware that also exposes its client, e.g. to `close()` it on shutdown. */
export type ThrottleMiddleware = RequestHandler & { client: ThrottleKitClient };

/**
 * Express middleware (docs/PRODUCT.md §12.2):
 *
 * ```ts
 * app.use(throttle({ baseUrl, apiKey, ruleId: "public-api-default", identify: (req) => req.header("x-api-key") }));
 * ```
 *
 * - Allowed: sets `X-RateLimit-*` headers and calls `next()`. The decision is on `res.locals.rateLimit`.
 * - Blocked: `429` with `Retry-After` (or your `onBlocked`).
 * - Rule disabled in ThrottleKit: allowed.
 * - ThrottleKit unreachable, slow or misconfigured: `onError`. `fail-open` calls `next()`;
 *   `fail-closed` sends `503` with `Retry-After: 1`. The cause goes to `onLimiterError`.
 */
export function throttle(options: ThrottleMiddlewareOptions): ThrottleMiddleware {
  const client = "client" in options ? options.client : new ThrottleKitClient(options);
  const onError: OnError = options.onError ?? "fail-open";
  if (onError !== "fail-open" && onError !== "fail-closed") {
    throw new TypeError(`throttle: onError must be "fail-open" or "fail-closed", got ${String(onError)}`);
  }
  const setHeaders = options.headers ?? true;
  const reportError = options.onLimiterError ?? defaultErrorReporter();

  const middleware = async (req: Request, res: Response, next: NextFunction): Promise<void> => {
    let decision: Decision;
    try {
      if (options.skip?.(req)) {
        next();
        return;
      }
      const ruleId = typeof options.ruleId === "function" ? options.ruleId(req) : options.ruleId;
      const rawIdentity = options.identify ? options.identify(req) : req.ip;
      const cost = typeof options.cost === "function" ? options.cost(req) : options.cost;
      if (cost !== undefined && (!Number.isInteger(cost) || cost < 1 || cost > 1000)) {
        throw new TypeError(`throttle: cost must be an integer from 1 to 1000, got ${cost}`);
      }
      const tier = options.attributes?.(req)?.tier;

      try {
        decision = await client.check({
          ruleId,
          identity: normalizeIdentity(rawIdentity ? rawIdentity : UNKNOWN_IDENTITY),
          ...(cost !== undefined && { cost }),
          ...(tier !== undefined && { attributes: { tier } }),
        });
      } catch (error) {
        if (!(error instanceof ThrottleKitError)) throw error;
        if (error.code === "rule_disabled") {
          next(); // switched off on purpose in ThrottleKit: not an error
          return;
        }
        reportError(error, req);
        if (onError === "fail-open") {
          next();
        } else {
          res.status(503).set("Retry-After", "1").json({
            error: "limiter_unavailable",
            message: "Rate limiting is temporarily unavailable. Try again shortly.",
          });
        }
        return;
      }

      res.locals.rateLimit = decision;
      if (setHeaders) {
        res.set({
          "X-RateLimit-Limit": String(decision.limit),
          "X-RateLimit-Remaining": String(decision.remaining),
          "X-RateLimit-Reset": String(decision.resetAt),
        });
      }
      if (decision.allowed) {
        next();
        return;
      }
      res.set("Retry-After", String(retryAfterSeconds(decision)));
      if (options.onBlocked) {
        options.onBlocked(req, res, decision);
      } else {
        res.status(429).json({
          error: "rate_limited",
          message: `Rate limit of ${decision.limit} exceeded`,
          retryAfterSeconds: retryAfterSeconds(decision),
        });
      }
    } catch (error) {
      next(error); // a bug in an option callback (identify, cost, ...): let Express' error handling see it
    }
  };
  return Object.assign(middleware, { client }) as ThrottleMiddleware;
}

/** Whole seconds, rounded up, at least 1. */
export function retryAfterSeconds(decision: Decision): number {
  return Math.max(1, Math.ceil(decision.retryAfterMs / 1000));
}

function defaultErrorReporter(): (error: ThrottleKitError) => void {
  let lastWarned = 0;
  let suppressed = 0;
  return (error) => {
    const now = Date.now();
    if (now - lastWarned < WARN_INTERVAL_MS) {
      suppressed++;
      return;
    }
    const extra = suppressed > 0 ? ` (${suppressed} similar errors suppressed)` : "";
    console.warn(`[throttlekit] could not get a decision: ${error.message}${extra}`);
    lastWarned = now;
    suppressed = 0;
  };
}
