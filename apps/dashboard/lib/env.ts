import "server-only";

/** Server-side env. Never import from client components: the admin key must not reach the browser. */
export const env = {
  limiterUrl: process.env.LIMITER_URL ?? "http://localhost:8080",
  /** Actuator (health, metrics) of the limiter; a separate port in production. */
  limiterManagementUrl: process.env.LIMITER_MANAGEMENT_URL ?? "http://localhost:8081",
  aggregatorUrl: process.env.AGGREGATOR_URL ?? "http://localhost:8090",
  /** Sent to the aggregator as a bearer token when it has AGGREGATOR_TOKEN set. */
  aggregatorToken: process.env.AGGREGATOR_TOKEN ?? "",
  adminKey: process.env.TK_ADMIN_KEY ?? "",
  /** Empty: no login (local development only). */
  dashboardPassword: process.env.DASHBOARD_PASSWORD ?? "",
  sessionSecret: process.env.SESSION_SECRET ?? "",
  grafanaUrl: process.env.GRAFANA_URL ?? "http://localhost:3001",
};
