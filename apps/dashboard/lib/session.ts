import "server-only";
import { createHmac, timingSafeEqual } from "node:crypto";
import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import { env } from "./env";

export const SESSION_COOKIE = "tk_session";
const SESSION_HOURS = 12;

/** True when DASHBOARD_PASSWORD is set; otherwise the dashboard is open (local development). */
export function authEnabled(): boolean {
  return env.dashboardPassword.length > 0;
}

function secret(): string {
  if (env.sessionSecret.length < 16) {
    throw new Error("SESSION_SECRET must be at least 16 characters when DASHBOARD_PASSWORD is set");
  }
  return env.sessionSecret;
}

function sign(payload: string): string {
  return createHmac("sha256", secret()).update(payload).digest("base64url");
}

/** `<expiresAtMs>.<hmac>`: nothing secret inside, tamper-proof. */
export function newSessionValue(now = Date.now()): { value: string; maxAge: number } {
  const expires = String(now + SESSION_HOURS * 3_600_000);
  return { value: `${expires}.${sign(expires)}`, maxAge: SESSION_HOURS * 3_600 };
}

export function isValidSession(value: string | undefined, now = Date.now()): boolean {
  if (!value) return false;
  const [expires, mac] = value.split(".");
  if (!expires || !mac) return false;
  const expected = Buffer.from(sign(expires));
  const given = Buffer.from(mac);
  return expected.length === given.length && timingSafeEqual(expected, given) && Number(expires) > now;
}

export function passwordMatches(candidate: string): boolean {
  const a = createHmac("sha256", "pw").update(candidate).digest();
  const b = createHmac("sha256", "pw").update(env.dashboardPassword).digest();
  return timingSafeEqual(a, b);
}

export async function isSignedIn(): Promise<boolean> {
  if (!authEnabled()) return true;
  return isValidSession((await cookies()).get(SESSION_COOKIE)?.value);
}

/** For pages: send anonymous visitors to /login. */
export async function requireSession(): Promise<void> {
  if (!(await isSignedIn())) redirect("/login");
}
