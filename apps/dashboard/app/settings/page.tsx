import { env } from "@/lib/env";
import { authEnabled, requireSession } from "@/lib/session";

export const dynamic = "force-dynamic";

async function probe(url: string): Promise<string> {
  try {
    const res = await fetch(url, { cache: "no-store", signal: AbortSignal.timeout(1500) });
    return res.status === 200 ? "ok" : `HTTP ${res.status}`;
  } catch {
    return "unreachable";
  }
}

export default async function SettingsPage() {
  await requireSession();
  const [limiter, aggregator] = await Promise.all([
    probe(`${env.limiterManagementUrl}/actuator/health`),
    probe(`${env.aggregatorUrl}/health`),
  ]);
  const rows: [string, string, string][] = [
    ["Limiter API", env.limiterUrl, ""],
    ["Limiter health", env.limiterManagementUrl, limiter],
    ["Aggregator", env.aggregatorUrl, aggregator],
    ["Admin key", env.adminKey ? `${env.adminKey.slice(0, 12)}…` : "not set (TK_ADMIN_KEY)", env.adminKey ? "" : "missing"],
    ["Login", authEnabled() ? "password (DASHBOARD_PASSWORD)" : "off: anyone who can reach this page is admin", ""],
  ];
  return (
    <div className="space-y-5">
      <h1 className="text-2xl font-semibold">Settings</h1>
      <div className="card">
        <table className="table">
          <tbody>
            {rows.map(([k, v, s]) => (
              <tr key={k}>
                <td className="w-48 text-white/60">{k}</td>
                <td className="font-mono text-xs">{v}</td>
                <td>{s && <span className={`pill ${s === "ok" ? "pill-ok" : "pill-bad"}`}>{s}</span>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <div className="card text-sm">
        <div className="card-title">Service metrics</div>
        <a className="text-indigo-300 hover:underline" href={env.grafanaUrl} target="_blank" rel="noreferrer">Grafana</a>
        <span className="text-white/50"> dashboards: service health, Redis, rules.</span>
      </div>
    </div>
  );
}
