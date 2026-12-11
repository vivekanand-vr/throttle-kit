"use server";

import { cookies, headers } from "next/headers";
import { redirect } from "next/navigation";
import { DEFAULT_LOGIN_LIMITS, LoginThrottle } from "@/lib/login-throttle";
import { newSessionValue, passwordMatches, SESSION_COOKIE } from "@/lib/session";

// One instance per server process, shared by every request (and surviving dev-mode module reloads).
const globalForThrottle = globalThis as unknown as { tkLoginThrottle?: LoginThrottle };
const throttle = (globalForThrottle.tkLoginThrottle ??= new LoginThrottle(DEFAULT_LOGIN_LIMITS));

/** Behind a proxy the first X-Forwarded-For entry is the client; without one, everyone shares "unknown". */
async function clientId(): Promise<string> {
  const h = await headers();
  return h.get("x-forwarded-for")?.split(",")[0]?.trim() || h.get("x-real-ip") || "unknown";
}

export async function login(_: { error?: string } | undefined, form: FormData): Promise<{ error?: string }> {
  const ticket = throttle.begin(await clientId());
  if (!ticket.ok) {
    const minutes = Math.max(1, Math.ceil(ticket.retryAfterSec / 60));
    return { error: `Too many attempts. Try again in ${minutes} minute${minutes === 1 ? "" : "s"}.` };
  }

  let success = false;
  try {
    const password = String(form.get("password") ?? "");
    success = passwordMatches(password);
    if (!success) {
      await new Promise((r) => setTimeout(r, 500)); // slow down guessing a little more
      return { error: "Wrong password" };
    }
  } finally {
    ticket.finish(success);
  }

  const session = newSessionValue();
  (await cookies()).set(SESSION_COOKIE, session.value, {
    httpOnly: true,
    sameSite: "strict",
    secure: process.env.SESSION_COOKIE_SECURE === "true",
    path: "/",
    maxAge: session.maxAge,
  });
  redirect("/");
}
