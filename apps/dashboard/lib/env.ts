import "server-only";

/** Server-side env. Never import from client components: the admin key must not reach the browser. */
export const env = {
  limiterUrl: process.env.LIMITER_URL ?? "http://localhost:8080",
  aggregatorUrl: process.env.AGGREGATOR_URL ?? "http://localhost:8090",
  adminKey: process.env.TK_ADMIN_KEY ?? "",
};
