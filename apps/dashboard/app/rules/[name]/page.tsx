import { notFound } from "next/navigation";
import type { AuditEntry, Rule } from "@throttlekit/contracts";
import { RuleEditor } from "@/components/rules/rule-editor";
import { requireSession } from "@/lib/session";
import { limiterJson } from "@/lib/upstream";

export const dynamic = "force-dynamic";

export default async function RulePage({ params }: { params: Promise<{ name: string }> }) {
  await requireSession();
  const name = decodeURIComponent((await params).name);
  const [{ status, body: rule }, { body: audit }] = await Promise.all([
    limiterJson<Rule>(`/v1/rules/${encodeURIComponent(name)}`),
    limiterJson<AuditEntry[]>(`/v1/audit?ruleId=${encodeURIComponent(name)}&limit=20`),
  ]);
  if (status === 404) notFound();
  if (!rule) return <div className="card text-sm text-red-400">Could not load the rule (HTTP {status}).</div>;

  return (
    <div className="space-y-5">
      <h1 className="text-2xl font-semibold font-mono">{rule.name}</h1>
      <RuleEditor rule={rule} />
      <div className="card">
        <div className="card-title">History</div>
        {audit && audit.length > 0 ? (
          <table className="table">
            <thead><tr><th>When</th><th>Who</th><th>Action</th><th>Change</th></tr></thead>
            <tbody>
              {audit.map((a) => (
                <tr key={a.id}>
                  <td className="whitespace-nowrap text-white/70">{new Date(a.at).toLocaleString("en-GB")}</td>
                  <td>{a.actor}</td>
                  <td><span className="pill pill-warn">{a.action}</span></td>
                  <td className="font-mono text-xs text-white/70">{describe(a)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        ) : (
          <p className="text-sm text-white/50">No history.</p>
        )}
      </div>
    </div>
  );
}

function describe(a: AuditEntry): string {
  const diff = a.diff as Record<string, unknown>;
  if (a.action === "UPDATED") {
    return Object.entries(diff)
      .filter(([k]) => k !== "rule")
      .map(([k, v]) => (Array.isArray(v) ? `${k}: ${JSON.stringify(v[0])} → ${JSON.stringify(v[1])}` : k))
      .join(", ");
  }
  return "";
}
