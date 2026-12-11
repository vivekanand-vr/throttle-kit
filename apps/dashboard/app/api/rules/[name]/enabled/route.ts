import { proxy } from "@/lib/upstream";

export const dynamic = "force-dynamic";

export async function PATCH(request: Request, { params }: { params: Promise<{ name: string }> }) {
  return proxy(request, "limiter", `/v1/rules/${encodeURIComponent((await params).name)}/enabled`, {
    body: await request.text(),
  });
}
