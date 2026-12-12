import { proxy } from "@/lib/upstream";

export const dynamic = "force-dynamic";
const ALLOWED = new Set(["summary", "timeseries", "top-throttled"]);

export async function GET(request: Request, { params }: { params: Promise<{ path: string[] }> }) {
  const [endpoint] = (await params).path;
  if (!endpoint || !ALLOWED.has(endpoint)) {
    return Response.json({ error: "not_found", message: "Unknown stats endpoint" }, { status: 404 });
  }
  return proxy(request, "aggregator", `/stats/${endpoint}${new URL(request.url).search}`);
}
