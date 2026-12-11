import { proxy } from "@/lib/upstream";

export const dynamic = "force-dynamic";

export async function POST(request: Request, { params }: { params: Promise<{ id: string }> }) {
  return proxy(request, "limiter", `/v1/keys/${encodeURIComponent((await params).id)}/revoke`, { body: "" });
}
