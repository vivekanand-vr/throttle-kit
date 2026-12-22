import { PageHeader } from "@/components/ui/page-header";
import { Status } from "@/components/ui/status";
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
  const rows: [string, React.ReactNode, string][] = [
    ["Limiter API", <Mono key="v">{env.limiterUrl}</Mono>, ""],
    ["Limiter health", <Mono key="v">{env.limiterManagementUrl}</Mono>, limiter],
    ["Aggregator", <Mono key="v">{env.aggregatorUrl}</Mono>, aggregator],
    ["Admin key", env.adminKey ? <Mono key="v">{env.adminKey.slice(0, 12)}…</Mono> : "not set (TK_ADMIN_KEY)", env.adminKey ? "" : "missing"],
    ["Login", authEnabled() ? "password (DASHBOARD_PASSWORD)" : "off: anyone who can reach this page is admin", ""],
    ["Service metrics", <a key="v" className="link" href={env.grafanaUrl} target="_blank" rel="noreferrer">Open Grafana</a>, ""],
  ];
  return (
    <>
      <PageHeader title="Settings">Read-only. These come from the dashboard&apos;s environment variables.</PageHeader>
      <dl className="border-t border-line text-sm">
        {rows.map(([label, value, state]) => (
          <div key={label} className="grid gap-x-6 gap-y-1 border-b border-line py-3.5 sm:grid-cols-[11rem_1fr_auto]">
            <dt className="text-muted">{label}</dt>
            <dd className="min-w-0 break-words">{value}</dd>
            {state && <dd><Status tone={state === "ok" ? "good" : "bad"}>{state}</Status></dd>}
          </div>
        ))}
      </dl>
    </>
  );
}

function Mono({ children }: { children: React.ReactNode }) {
  return <span className="font-mono text-[13px]">{children}</span>;
}
