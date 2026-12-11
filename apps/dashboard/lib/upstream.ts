import "server-only";
import { env } from "./env";
import { isSignedIn } from "./session";

const FORWARDED_HEADERS = ["content-type", "etag", "location", "retry-after", "x-request-id"];

/**
 * Forwards a dashboard API call to the limiter (with the ADMIN key) or the aggregator, server-side,
 * after checking the dashboard session. The browser never sees the admin key.
 */
export async function proxy(
  request: Request,
  target: "limiter" | "aggregator",
  path: string,
  init: { method?: string; body?: string; headers?: Record<string, string> } = {},
): Promise<Response> {
  if (!(await isSignedIn())) {
    return Response.json({ error: "unauthorized", message: "Sign in to the dashboard" }, { status: 401 });
  }
  const base = target === "limiter" ? env.limiterUrl : env.aggregatorUrl;
  const headers: Record<string, string> = { accept: "application/json", ...init.headers };
  if (target === "limiter") headers.authorization = `Bearer ${env.adminKey}`;
  else if (env.aggregatorToken) headers.authorization = `Bearer ${env.aggregatorToken}`;
  if (init.body !== undefined) headers["content-type"] = "application/json";

  let upstream: Response;
  try {
    upstream = await fetch(`${base}${path}`, {
      method: init.method ?? request.method,
      headers,
      body: init.body,
      cache: "no-store",
      signal: AbortSignal.timeout(10_000),
    });
  } catch {
    return Response.json(
      { error: "upstream_unavailable", message: `The ${target} is not reachable from the dashboard server` },
      { status: 502 },
    );
  }
  const out = new Headers();
  for (const name of FORWARDED_HEADERS) {
    const value = upstream.headers.get(name);
    if (value) out.set(name, value);
  }
  return new Response(upstream.status === 204 ? null : await upstream.text(), { status: upstream.status, headers: out });
}

/** Server components: GET JSON from the limiter with the admin key; null on any failure. */
export async function limiterJson<T>(path: string): Promise<{ status: number; body: T | null }> {
  try {
    const res = await fetch(`${env.limiterUrl}${path}`, {
      headers: { authorization: `Bearer ${env.adminKey}`, accept: "application/json" },
      cache: "no-store",
      signal: AbortSignal.timeout(10_000),
    });
    return { status: res.status, body: res.ok ? ((await res.json()) as T) : null };
  } catch {
    return { status: 502, body: null };
  }
}
