import { env } from "@/lib/env";

export const dynamic = "force-dynamic";

/** Reports whether the limiter and aggregator are reachable from the dashboard server. */
export async function GET() {
  const [limiter, aggregator] = await Promise.all([
    probe(`${env.limiterUrl.replace(":8080", ":8081")}/actuator/health`),
    probe(`${env.aggregatorUrl}/health`),
  ]);
  return Response.json({ dashboard: "ok", limiter, aggregator });
}

async function probe(url: string): Promise<"ok" | "down"> {
  try {
    const res = await fetch(url, { cache: "no-store", signal: AbortSignal.timeout(1000) });
    return res.ok ? "ok" : "down";
  } catch {
    return "down";
  }
}
