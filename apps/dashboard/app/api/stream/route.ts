import { env } from "@/lib/env";
import { isSignedIn } from "@/lib/session";

export const dynamic = "force-dynamic";

/** Pipes the aggregator's SSE feed to the browser (docs/PRODUCT.md §13.4). */
export async function GET(request: Request) {
  if (!(await isSignedIn())) return new Response("unauthorized", { status: 401 });
  try {
    const upstream = await fetch(`${env.aggregatorUrl}/stream`, {
      cache: "no-store",
      signal: request.signal,
      headers: {
        accept: "text/event-stream",
        ...(env.aggregatorToken ? { authorization: `Bearer ${env.aggregatorToken}` } : {}),
      },
    });
    if (!upstream.ok || !upstream.body) {
      return new Response("aggregator stream unavailable", { status: 503 });
    }
    return new Response(upstream.body, {
      headers: { "content-type": "text/event-stream", "cache-control": "no-cache, no-transform", connection: "keep-alive" },
    });
  } catch {
    return new Response("aggregator stream unavailable", { status: 503 });
  }
}
