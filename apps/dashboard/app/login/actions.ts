"use server";

import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import { newSessionValue, passwordMatches, SESSION_COOKIE } from "@/lib/session";

export async function login(_: { error?: string } | undefined, form: FormData): Promise<{ error?: string }> {
  const password = String(form.get("password") ?? "");
  if (!passwordMatches(password)) {
    await new Promise((r) => setTimeout(r, 500)); // slow down guessing
    return { error: "Wrong password" };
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
