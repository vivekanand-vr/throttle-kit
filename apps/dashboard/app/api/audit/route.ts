import { proxy } from "@/lib/upstream";

export const dynamic = "force-dynamic";

export function GET(request: Request) {
  return proxy(request, "limiter", `/v1/audit${new URL(request.url).search}`);
}
