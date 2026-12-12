import { proxy } from "@/lib/upstream";

export const dynamic = "force-dynamic";
type Params = { params: Promise<{ name: string }> };

export async function GET(request: Request, { params }: Params) {
  return proxy(request, "limiter", `/v1/rules/${encodeURIComponent((await params).name)}`);
}

export async function PUT(request: Request, { params }: Params) {
  const ifMatch = request.headers.get("if-match");
  return proxy(request, "limiter", `/v1/rules/${encodeURIComponent((await params).name)}`, {
    body: await request.text(),
    headers: ifMatch ? { "if-match": ifMatch } : {},
  });
}

export async function DELETE(request: Request, { params }: Params) {
  return proxy(request, "limiter", `/v1/rules/${encodeURIComponent((await params).name)}`);
}
