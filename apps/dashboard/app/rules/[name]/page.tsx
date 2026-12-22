import { notFound } from "next/navigation";
import type { AuditEntry, Rule } from "@throttlekit/contracts";
import { RuleEditor } from "@/components/rules/rule-editor";
import { PageHeader } from "@/components/ui/page-header";
import { ErrorNote } from "@/components/ui/status";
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
  if (!rule) return <ErrorNote>Could not load the rule (HTTP {status}).</ErrorNote>;

  return (
    <>
      <PageHeader title={rule.name}>Version {rule.version}</PageHeader>
      <RuleEditor rule={rule} />
      <section className="mt-14">
        <h2 className="section-title mb-3">History</h2>
        {audit && audit.length > 0 ? (
          <div className="table-wrap">
            <table className="table">
              <thead><tr><th>When</th><th>Who</th><th>Action</th><th>Change</th></tr></thead>
              <tbody>
                {audit.map((a) => (
                  <tr key={a.id}>
                    <td className="whitespace-nowrap text-muted">{new Date(a.at).toLocaleString("en-GB")}</td>
                    <td className="whitespace-nowrap">{a.actor}</td>
                    <td>{a.action.charAt(0) + a.action.slice(1).toLowerCase()}</td>
                    <td className="font-mono text-[13px]">{describe(a)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : (
          <p className="text-sm text-muted">{audit ? "No history." : "Could not load the history."}</p>
        )}
      </section>
    </>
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
