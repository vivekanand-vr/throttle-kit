import Link from "next/link";
import type { Rule } from "@throttlekit/contracts";
import { EnabledToggle } from "@/components/rules/enabled-toggle";
import { PageHeader } from "@/components/ui/page-header";
import { ErrorNote } from "@/components/ui/status";
import { formatAlgorithm, formatNumber, formatWindow } from "@/lib/format";
import { requireSession } from "@/lib/session";
import { limiterJson } from "@/lib/upstream";

export const dynamic = "force-dynamic";

export default async function RulesPage() {
  await requireSession();
  const { status, body: rules } = await limiterJson<Rule[]>("/v1/rules");

  return (
    <>
      <PageHeader title="Rules" actions={<Link href="/rules/new" className="btn btn-primary">New rule</Link>} />
      {rules === null ? (
        <ErrorNote>Could not load rules from the limiter (HTTP {status}).</ErrorNote>
      ) : rules.length === 0 ? (
        <p className="border-t border-line py-10 text-sm text-muted">No rules yet. Create one to start limiting.</p>
      ) : (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                <th>Name</th><th>Algorithm</th><th className="num">Limit</th><th className="num">Burst</th>
                <th>On Redis failure</th><th className="num">Overrides</th><th className="num">Version</th><th>Enabled</th>
              </tr>
            </thead>
            <tbody>
              {rules.map((r) => (
                <tr key={r.name}>
                  <td className="whitespace-nowrap"><Link href={`/rules/${encodeURIComponent(r.name)}`} className="link">{r.name}</Link></td>
                  <td className="whitespace-nowrap">{formatAlgorithm(r.algorithm)}</td>
                  <td className="num whitespace-nowrap">{formatNumber(r.limitCount)} / {formatWindow(r.windowSeconds)}</td>
                  <td className="num">{r.burst ?? "–"}</td>
                  <td className="whitespace-nowrap">{r.failureMode === "FAIL_OPEN" ? "Fail-open" : "Fail-closed"}</td>
                  <td className="num">{r.overrides?.length ?? 0}</td>
                  <td className="num">v{r.version}</td>
                  <td><EnabledToggle name={r.name} enabled={r.enabled !== false} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}
