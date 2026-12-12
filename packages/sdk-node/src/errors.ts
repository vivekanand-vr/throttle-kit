/**
 * Why ThrottleKit couldn't make a decision.
 * - `timeout`: no answer within `timeoutMs`
 * - `network`: connection refused, reset, DNS failure, ...
 * - `http`: ThrottleKit answered with an error status (see `status`, `code`, `requestId`)
 * - `invalid_response`: a 200 whose body isn't a decision
 */
export type ThrottleKitErrorKind = "timeout" | "network" | "http" | "invalid_response";

export class ThrottleKitError extends Error {
  override readonly name = "ThrottleKitError";

  constructor(
    readonly kind: ThrottleKitErrorKind,
    message: string,
    readonly details: {
      status?: number;
      /** ThrottleKit's machine-readable error, e.g. `rule_not_found`, `unauthorized`. */
      code?: string;
      requestId?: string;
      cause?: unknown;
    } = {},
  ) {
    super(message, { cause: details.cause });
  }

  get status(): number | undefined {
    return this.details.status;
  }

  get code(): string | undefined {
    return this.details.code;
  }

  get requestId(): string | undefined {
    return this.details.requestId;
  }
}
