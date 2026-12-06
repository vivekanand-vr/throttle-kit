import { env } from "@/lib/env";

export const dynamic = "force-dynamic";

/**
 * Proxies the aggregator's SSE feed to the browser (docs/PRODUCT.md §13.4).
 * The aggregator's /stream endpoint arrives in Phase 7; until then this returns 503.
 */
export async function GET(request: Request) {
  try {
    const upstream = await fetch(`${env.aggregatorUrl}/stream`, {
      cache: "no-store",
      signal: request.signal,
      headers: { accept: "text/event-stream" },
    });
    if (!upstream.ok || !upstream.body) {
      return new Response("aggregator stream unavailable", { status: 503 });
    }
    return new Response(upstream.body, {
      headers: {
        "content-type": "text/event-stream",
        "cache-control": "no-cache, no-transform",
        connection: "keep-alive",
      },
    });
  } catch {
    return new Response("aggregator stream unavailable", { status: 503 });
  }
}
