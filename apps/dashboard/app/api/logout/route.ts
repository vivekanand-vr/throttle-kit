import { cookies } from "next/headers";
import { SESSION_COOKIE } from "@/lib/session";

export async function POST() {
  (await cookies()).delete(SESSION_COOKIE);
  // Relative Location: `new URL("/login", request.url)` resolves against the server's bind address
  // (http://0.0.0.0:3000 in Docker), a different origin from the page, and the CSP `form-action 'self'`
  // blocks a form post that redirects there, so the click appeared to do nothing until a manual refresh.
  return new Response(null, { status: 303, headers: { Location: "/login", "Cache-Control": "no-store" } });
}
