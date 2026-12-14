import Link from "next/link";
import type { Rule } from "@throttlekit/contracts";
import { EnabledToggle } from "@/components/rules/enabled-toggle";
import { formatWindow } from "@/lib/format";
import { requireSession } from "@/lib/session";
import { limiterJson } from "@/lib/upstream";

export const dynamic = "force-dynamic";

export default async function RulesPage() {
  await requireSession();
  const { status, body: rules } = await limiterJson<Rule[]>("/v1/rules");

  return (
    <div className="space-y-5">
      <div className="flex items-center justify-between">
        <h1 className="text-2xl font-semibold">Rules</h1>
        <Link href="/rules/new" className="btn btn-primary">New rule</Link>
      </div>
      {rules === null ? (
        <div className="card text-sm text-red-400">Could not load rules from the limiter (HTTP {status}).</div>
      ) : rules.length === 0 ? (
        <div className="card text-sm text-white/60">No rules yet. Create one to start limiting.</div>
      ) : (
        <div className="card">
          <table className="table">
            <thead>
              <tr><th>Name</th><th>Algorithm</th><th>Limit</th><th>Burst</th><th>On Redis failure</th><th>Overrides</th><th>Version</th><th>Status</th></tr>
            </thead>
            <tbody>
              {rules.map((r) => (
                <tr key={r.name}>
                  <td><Link href={`/rules/${encodeURIComponent(r.name)}`} className="text-indigo-300 hover:underline">{r.name}</Link></td>
                  <td className="font-mono text-xs">{r.algorithm}</td>
                  <td>{r.limitCount} / {formatWindow(r.windowSeconds)}</td>
                  <td>{r.burst ?? "–"}</td>
                  <td><span className={`pill ${r.failureMode === "FAIL_OPEN" ? "pill-warn" : "pill-bad"}`}>{r.failureMode}</span></td>
                  <td>{r.overrides?.length ?? 0}</td>
                  <td>v{r.version}</td>
                  <td><EnabledToggle name={r.name} enabled={r.enabled !== false} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
