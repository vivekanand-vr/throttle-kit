import { redirect } from "next/navigation";
import { authEnabled } from "@/lib/session";
import { LoginForm } from "./login-form";

// Reads DASHBOARD_PASSWORD, which only exists at runtime. Without this, Next.js prerenders the page at build time
// (password unset), so every production image redirected /login to / and / back to /login: a redirect loop.
export const dynamic = "force-dynamic";

export default function LoginPage() {
  if (!authEnabled()) redirect("/");
  return (
    <div className="mx-auto mt-24 max-w-sm card">
      <h1 className="mb-1 text-xl font-semibold">ThrottleKit</h1>
      <p className="mb-6 text-sm text-white/60">Sign in to manage rate limits.</p>
      <LoginForm />
    </div>
  );
}
