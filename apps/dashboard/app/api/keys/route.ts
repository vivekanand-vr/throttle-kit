import { proxy } from "@/lib/upstream";

export const dynamic = "force-dynamic";

export function GET(request: Request) {
  return proxy(request, "limiter", "/v1/keys");
}

export async function POST(request: Request) {
  return proxy(request, "limiter", "/v1/keys", { body: await request.text() });
}
