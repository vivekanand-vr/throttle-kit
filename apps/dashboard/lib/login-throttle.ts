/**
 * Limits password guesses on the login form (issue 018). The dashboard holds the ADMIN key, so its password
 * protects every rule and service key.
 *
 * Two limits over a sliding window, each counting failed attempts *and* attempts still being checked, so a
 * burst of parallel guesses can't all get through before the first failure is recorded:
 *  - per client (IP): 5 per 15 minutes. A correct password clears that client's failures.
 *  - global: 30 per 15 minutes, so rotating IPs (or spoofing X-Forwarded-For) doesn't help either.
 *
 * In-process, so it protects one dashboard instance: with several instances each has its own counters. It
 * also means an attacker can lock the admin out for up to one window; the alternative is no limit at all.
 * No `server-only` import: this is plain logic with no secrets, and it is unit-tested directly.
 */

export interface LoginThrottleOptions {
  perClient: number;
  global: number;
  windowMs: number;
}

export const DEFAULT_LOGIN_LIMITS: LoginThrottleOptions = { perClient: 5, global: 30, windowMs: 15 * 60_000 };

interface Bucket {
  /** When each recent failed attempt happened. */
  failures: number[];
  /** Attempts whose password is being checked right now. */
  pending: number;
}

export type LoginTicket =
  | {
      ok: true;
      /** Report the outcome of the password check. Counts once, however often it is called. */
      finish: (success: boolean) => void;
    }
  | { ok: false; retryAfterSec: number };

const MAX_TRACKED_CLIENTS = 1_000;

export class LoginThrottle {
  private readonly clients = new Map<string, Bucket>();
  private readonly everyone: Bucket = { failures: [], pending: 0 };

  constructor(
    private readonly options: LoginThrottleOptions = DEFAULT_LOGIN_LIMITS,
    private readonly now: () => number = Date.now,
  ) {}

  /** Call before looking at the password. If `ok` is false, refuse without checking it. */
  begin(client: string): LoginTicket {
    const at = this.now();
    this.prune(this.everyone, at);
    const bucket = this.clients.get(client) ?? { failures: [], pending: 0 };
    this.prune(bucket, at);

    const waits = [
      this.waitFor(bucket, this.options.perClient, at),
      this.waitFor(this.everyone, this.options.global, at),
    ].filter((w): w is number => w !== null);
    if (waits.length > 0) {
      return { ok: false, retryAfterSec: Math.ceil(Math.max(...waits) / 1000) };
    }

    bucket.pending++;
    this.everyone.pending++;
    this.clients.set(client, bucket);
    this.forgetIdleClients(at);

    let finished = false;
    return {
      ok: true,
      finish: (success) => {
        if (finished) return;
        finished = true;
        bucket.pending--;
        this.everyone.pending--;
        if (success) {
          bucket.failures = []; // a legitimate user isn't punished for earlier typos
        } else {
          const failedAt = this.now();
          bucket.failures.push(failedAt);
          this.everyone.failures.push(failedAt);
        }
      },
    };
  }

  /** Milliseconds until a slot frees up, or null if there is one now. */
  private waitFor(bucket: Bucket, limit: number, at: number): number | null {
    if (bucket.failures.length + bucket.pending < limit) return null;
    const oldest = bucket.failures[0];
    return oldest === undefined ? 1_000 : Math.max(1_000, oldest + this.options.windowMs - at);
  }

  private prune(bucket: Bucket, at: number): void {
    const cutoff = at - this.options.windowMs;
    while (bucket.failures.length > 0 && bucket.failures[0]! <= cutoff) bucket.failures.shift();
  }

  /** Keeps the map small if someone sends guesses with endlessly changing client ids. */
  private forgetIdleClients(at: number): void {
    if (this.clients.size <= MAX_TRACKED_CLIENTS) return;
    for (const [client, bucket] of this.clients) {
      this.prune(bucket, at);
      if (bucket.failures.length === 0 && bucket.pending === 0) this.clients.delete(client);
    }
  }
}
