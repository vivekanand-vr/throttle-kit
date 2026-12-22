import { redirect } from "next/navigation";
import { authEnabled } from "@/lib/session";
import { LoginForm } from "./login-form";

// Reads DASHBOARD_PASSWORD, which only exists at runtime. Without this, Next.js prerenders the page at build time
// (password unset), so every production image redirected /login to / and / back to /login: a redirect loop.
export const dynamic = "force-dynamic";

export default function LoginPage() {
  if (!authEnabled()) redirect("/");
  return (
    <div className="mx-auto mt-[18vh] max-w-xs">
      <h1 className="text-2xl font-semibold tracking-tight">ThrottleKit</h1>
      <p className="mt-1 mb-8 text-sm text-muted">Sign in to manage rate limits.</p>
      <LoginForm />
    </div>
  );
}
