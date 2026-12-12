import { proxy } from "@/lib/upstream";

export const dynamic = "force-dynamic";

export function GET(request: Request) {
  return proxy(request, "limiter", "/v1/rules");
}

export async function POST(request: Request) {
  return proxy(request, "limiter", "/v1/rules", { body: await request.text() });
}
