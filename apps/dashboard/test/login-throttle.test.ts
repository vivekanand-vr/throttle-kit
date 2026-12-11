import { describe, expect, it } from "vitest";
import { LoginThrottle } from "../lib/login-throttle";

const MINUTE = 60_000;
const limits = { perClient: 5, global: 12, windowMs: 15 * MINUTE };

function setup() {
  let now = 1_000_000;
  const throttle = new LoginThrottle(limits, () => now);
  return { throttle, advance: (ms: number) => (now += ms) };
}

/** One full attempt: begin, then report the outcome. Returns whether it was allowed to try. */
function attempt(throttle: LoginThrottle, client: string, success = false): boolean {
  const ticket = throttle.begin(client);
  if (!ticket.ok) return false;
  ticket.finish(success);
  return true;
}

describe("login throttle (issue 018)", () => {
  it("refuses the 6th wrong attempt from one client without letting it check the password", () => {
    const { throttle } = setup();
    for (let i = 0; i < 5; i++) expect(attempt(throttle, "1.1.1.1")).toBe(true);

    const sixth = throttle.begin("1.1.1.1");

    expect(sixth.ok).toBe(false);
    if (!sixth.ok) expect(sixth.retryAfterSec).toBeGreaterThan(0);
  });

  it("works again once the window has passed", () => {
    const { throttle, advance } = setup();
    for (let i = 0; i < 5; i++) attempt(throttle, "1.1.1.1");
    expect(throttle.begin("1.1.1.1").ok).toBe(false);

    advance(15 * MINUTE + 1);

    expect(attempt(throttle, "1.1.1.1", true)).toBe(true);
  });

  it("parallel guesses can't all slip through before the first failure is recorded", () => {
    const { throttle } = setup();
    const tickets = Array.from({ length: 100 }, () => throttle.begin("1.1.1.1"));

    expect(tickets.filter((t) => t.ok)).toHaveLength(5);
  });

  it("a correct password clears that client's earlier failures", () => {
    const { throttle } = setup();
    for (let i = 0; i < 4; i++) attempt(throttle, "1.1.1.1");
    expect(attempt(throttle, "1.1.1.1", true)).toBe(true);

    for (let i = 0; i < 5; i++) expect(attempt(throttle, "1.1.1.1")).toBe(true);
    expect(throttle.begin("1.1.1.1").ok).toBe(false);
  });

  it("one client being blocked doesn't block another", () => {
    const { throttle } = setup();
    for (let i = 0; i < 5; i++) attempt(throttle, "1.1.1.1");

    expect(throttle.begin("1.1.1.1").ok).toBe(false);
    expect(attempt(throttle, "2.2.2.2", true)).toBe(true);
  });

  it("the global limit stops guesses spread over many clients", () => {
    const { throttle } = setup();
    let allowed = 0;
    for (let i = 0; i < 40; i++) if (attempt(throttle, `10.0.0.${i}`)) allowed++;

    expect(allowed).toBe(12);
  });

  it("finish() counts once even if called twice", () => {
    const { throttle } = setup();
    const ticket = throttle.begin("1.1.1.1");
    if (!ticket.ok) throw new Error("expected a ticket");
    ticket.finish(false);
    ticket.finish(false);

    for (let i = 0; i < 4; i++) expect(attempt(throttle, "1.1.1.1")).toBe(true);
    expect(throttle.begin("1.1.1.1").ok).toBe(false);
  });

  it("retryAfterSec points at when the oldest failure leaves the window", () => {
    const { throttle, advance } = setup();
    for (let i = 0; i < 5; i++) {
      attempt(throttle, "1.1.1.1");
      advance(MINUTE);
    }

    const blocked = throttle.begin("1.1.1.1");

    expect(blocked.ok).toBe(false);
    if (!blocked.ok) expect(blocked.retryAfterSec).toBe(10 * 60); // the first failure was 5 minutes ago
  });
});
