import { env } from "@/lib/env";
import { isSignedIn } from "@/lib/session";

export const dynamic = "force-dynamic";

/** Whether the limiter (and its Redis) and the aggregator are reachable from the dashboard server. */
export async function GET() {
  if (!(await isSignedIn())) return Response.json({ error: "unauthorized" }, { status: 401 });
  const [limiter, aggregator] = await Promise.all([
    probe(`${env.limiterManagementUrl}/actuator/health`),
    probe(`${env.aggregatorUrl}/health`),
  ]);
  const redis = limiter.body?.components?.redis?.status ?? null;
  const circuit = limiter.body?.components?.circuitBreakers?.details?.redis?.details?.state ?? null;
  return Response.json({
    dashboard: "ok",
    limiter: limiter.ok ? "ok" : "down",
    redis: redis === "UP" ? "ok" : redis ? "down" : "unknown",
    circuit,
    aggregator: aggregator.ok ? "ok" : "down",
  });
}

type Health = { components?: Record<string, { status?: string; details?: Record<string, { details?: { state?: string } }> }> };

async function probe(url: string): Promise<{ ok: boolean; body: Health | null }> {
  try {
    const res = await fetch(url, { cache: "no-store", signal: AbortSignal.timeout(1500) });
    const body = (await res.json().catch(() => null)) as Health | null;
    // Spring answers 503 when a component (e.g. Redis) is down, but the limiter itself is up.
    return { ok: res.status === 200 || res.status === 503, body };
  } catch {
    return { ok: false, body: null };
  }
}
