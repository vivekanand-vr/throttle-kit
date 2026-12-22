"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import type { Algorithm, FailureMode, Rule, RuleOverride, SimulateResponse } from "@throttlekit/contracts";
import { Bar, CartesianGrid, ComposedChart, ResponsiveContainer, Scatter, Tooltip, XAxis, YAxis } from "recharts";
import { axisProps, ChartTooltip, gridProps, LegendKey } from "@/components/ui/chart";
import { Select } from "@/components/ui/select";
import { ErrorNote } from "@/components/ui/status";
import { Switch } from "@/components/ui/switch";
import { ALGORITHMS, errorMessage } from "@/lib/format";

const usesBurst = (a: Algorithm) => a === "TOKEN_BUCKET" || a === "LEAKY_BUCKET";

type Form = {
  name: string;
  description: string;
  algorithm: Algorithm;
  limitCount: string;
  windowSeconds: string;
  burst: string;
  failureMode: FailureMode;
  enabled: boolean;
  overrides: { match: string; limitCount: string; windowSeconds: string; burst: string }[];
};

function toForm(rule?: Rule): Form {
  return {
    name: rule?.name ?? "",
    description: rule?.description ?? "",
    algorithm: rule?.algorithm ?? "SLIDING_WINDOW",
    limitCount: String(rule?.limitCount ?? 100),
    windowSeconds: String(rule?.windowSeconds ?? 60),
    burst: rule?.burst ? String(rule.burst) : "",
    failureMode: rule?.failureMode ?? "FAIL_OPEN",
    enabled: rule?.enabled !== false,
    overrides: (rule?.overrides ?? []).map((o) => ({
      match: o.match,
      limitCount: String(o.limitCount),
      windowSeconds: String(o.windowSeconds),
      burst: o.burst ? String(o.burst) : "",
    })),
  };
}

const num = (s: string) => (s.trim() === "" ? null : Number(s));

export function RuleEditor({ rule }: { rule?: Rule }) {
  const router = useRouter();
  const isNew = !rule;
  const [form, setForm] = useState<Form>(() => toForm(rule));
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const set = <K extends keyof Form>(key: K, value: Form[K]) => setForm((f) => ({ ...f, [key]: value }));

  const setOverride = (i: number, patch: Partial<Form["overrides"][number]>) =>
    set("overrides", form.overrides.map((o, j) => (j === i ? { ...o, ...patch } : o)));

  const body = () => ({
    name: form.name.trim(),
    description: form.description.trim() || null,
    algorithm: form.algorithm,
    limitCount: num(form.limitCount),
    windowSeconds: num(form.windowSeconds),
    burst: usesBurst(form.algorithm) ? num(form.burst) : null,
    failureMode: form.failureMode,
    enabled: form.enabled,
    overrides: form.overrides.map(
      (o): RuleOverride => ({
        match: o.match.trim(),
        limitCount: Number(o.limitCount),
        windowSeconds: Number(o.windowSeconds),
        burst: usesBurst(form.algorithm) ? num(o.burst) : null,
      }),
    ),
  });

  async function save() {
    setSaving(true);
    setError(null);
    const res = await fetch(isNew ? "/api/rules" : `/api/rules/${encodeURIComponent(rule.name)}`, {
      method: isNew ? "POST" : "PUT",
      headers: { "content-type": "application/json", ...(isNew ? {} : { "if-match": `"${rule.version}"` }) },
      body: JSON.stringify(body()),
    });
    setSaving(false);
    if (!res.ok) {
      setError(await errorMessage(res));
      return;
    }
    router.push("/rules");
    router.refresh();
  }

  async function remove() {
    if (!rule || !confirm(`Delete rule '${rule.name}'? Apps using it will get rule_not_found.`)) return;
    const res = await fetch(`/api/rules/${encodeURIComponent(rule.name)}`, { method: "DELETE" });
    if (!res.ok) {
      setError(await errorMessage(res));
      return;
    }
    router.push("/rules");
    router.refresh();
  }

  return (
    <div className="grid grid-cols-1 gap-12 lg:grid-cols-2 lg:gap-16">
      <form
        className="space-y-6"
        onSubmit={(e) => {
          e.preventDefault();
          void save();
        }}
      >
        {isNew && (
          <Field label="Name" htmlFor="rule-name">
            <input id="rule-name" className="input w-full" value={form.name} onChange={(e) => set("name", e.target.value)} placeholder="payments-strict" />
          </Field>
        )}
        <Field label="Description" htmlFor="rule-description">
          <input id="rule-description" className="input w-full" value={form.description} onChange={(e) => set("description", e.target.value)} />
        </Field>
        <Field label="Algorithm" htmlFor="rule-algorithm">
          <Select id="rule-algorithm" className="w-full" value={form.algorithm} onChange={(v) => set("algorithm", v)} options={ALGORITHMS} />
        </Field>
        <Field label="Limit" htmlFor="rule-limit">
          <div className="flex items-center gap-2.5 text-sm text-muted">
            <input id="rule-limit" className="input w-24" inputMode="numeric" value={form.limitCount} onChange={(e) => set("limitCount", e.target.value)} />
            requests per
            <input aria-label="Window in seconds" className="input w-24" inputMode="numeric" value={form.windowSeconds} onChange={(e) => set("windowSeconds", e.target.value)} />
            seconds
          </div>
        </Field>
        {usesBurst(form.algorithm) && (
          <Field label="Burst" htmlFor="rule-burst" hint="Bucket capacity. Leave empty to use the limit.">
            <input id="rule-burst" className="input w-24" inputMode="numeric" value={form.burst} placeholder={form.limitCount} onChange={(e) => set("burst", e.target.value)} />
          </Field>
        )}
        <fieldset className="min-w-0">
          <legend className="mb-1.5 text-sm font-medium">On Redis failure</legend>
          <div className="flex flex-wrap gap-x-6 gap-y-2 text-sm">
            {(["FAIL_OPEN", "FAIL_CLOSED"] as FailureMode[]).map((m) => (
              <label key={m} className="flex cursor-pointer items-center gap-2 py-1">
                <input type="radio" name="failureMode" className="size-4 accent-ink" checked={form.failureMode === m} onChange={() => set("failureMode", m)} />
                {m === "FAIL_OPEN" ? "Fail-open (limit locally)" : "Fail-closed (block)"}
              </label>
            ))}
          </div>
        </fieldset>
        <div className="flex items-center justify-between border-y border-line py-3.5">
          <label htmlFor="rule-enabled" className="text-sm font-medium">Enabled</label>
          <Switch id="rule-enabled" checked={form.enabled} onChange={(v) => set("enabled", v)} />
        </div>
        <fieldset className="min-w-0">
          <legend className="text-sm font-medium">Overrides</legend>
          <p className="mt-1 mb-3 text-sm text-muted">
            Match <code className="font-mono text-[13px]">key:&lt;identity&gt;</code> or <code className="font-mono text-[13px]">tier:&lt;tier&gt;</code>. Identity overrides win over tier overrides.
          </p>
          <div className="space-y-2.5">
            {form.overrides.map((o, i) => (
              <div key={i} className="flex items-center gap-2 text-sm text-muted">
                <input aria-label="Match" className="input min-w-0 flex-1 font-mono text-[13px]" placeholder="tier:enterprise" value={o.match} onChange={(e) => setOverride(i, { match: e.target.value })} />
                <input aria-label="Limit" className="input w-16 sm:w-20" inputMode="numeric" value={o.limitCount} onChange={(e) => setOverride(i, { limitCount: e.target.value })} />
                /
                <input aria-label="Window in seconds" className="input w-14 sm:w-18" inputMode="numeric" value={o.windowSeconds} onChange={(e) => setOverride(i, { windowSeconds: e.target.value })} />
                s
                <button type="button" aria-label="Remove override" className="grid size-8 shrink-0 place-items-center rounded-md hover:bg-subtle hover:text-ink" onClick={() => set("overrides", form.overrides.filter((_, j) => j !== i))}>
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" aria-hidden="true"><path d="M6 6l12 12M18 6 6 18" /></svg>
                </button>
              </div>
            ))}
            <button type="button" className="btn" onClick={() => set("overrides", [...form.overrides, { match: "tier:", limitCount: form.limitCount, windowSeconds: form.windowSeconds, burst: "" }])}>
              Add override
            </button>
          </div>
        </fieldset>
        {error && <ErrorNote>{error}</ErrorNote>}
        <div className="flex gap-2.5 border-t border-line pt-6">
          <button className="btn btn-primary" disabled={saving}>{saving ? "Saving…" : "Save rule"}</button>
          <Link href="/rules" className="btn">Cancel</Link>
          {!isNew && <button type="button" className="btn btn-danger ml-auto" onClick={remove}>Delete</button>}
        </div>
      </form>
      <Simulator ruleName={rule?.name} draft={{
        algorithm: form.algorithm,
        limitCount: num(form.limitCount),
        windowSeconds: num(form.windowSeconds),
        burst: usesBurst(form.algorithm) ? num(form.burst) : null,
      }} />
    </div>
  );
}

function Field({ label, htmlFor, hint, children }: { label: string; htmlFor: string; hint?: string; children: React.ReactNode }) {
  return (
    <div>
      <label htmlFor={htmlFor} className="mb-1.5 block text-sm font-medium">{label}</label>
      {children}
      {hint && <p className="mt-1.5 text-sm text-muted">{hint}</p>}
    </div>
  );
}

type Draft = { algorithm: Algorithm; limitCount: number | null; windowSeconds: number | null; burst: number | null };

function Simulator({ ruleName, draft }: { ruleName?: string; draft: Draft }) {
  const [requests, setRequests] = useState("30");
  const [overSeconds, setOverSeconds] = useState("10");
  const [shape, setShape] = useState("UNIFORM");
  const [result, setResult] = useState<SimulateResponse | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [running, setRunning] = useState(false);

  async function run() {
    if (!ruleName) return;
    setRunning(true);
    setError(null);
    const res = await fetch(`/api/rules/${encodeURIComponent(ruleName)}/simulate`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        draft: Object.fromEntries(Object.entries(draft).filter(([, v]) => v !== null)),
        pattern: { requests: Number(requests), overSeconds: Number(overSeconds), shape },
      }),
    });
    setRunning(false);
    if (!res.ok) {
      setError(await errorMessage(res));
      return;
    }
    setResult((await res.json()) as SimulateResponse);
  }

  // A blocked request has nothing remaining, so it is drawn as a dot on the baseline instead of a bar.
  const chart = (result?.timeline ?? []).map((p, i) => ({
    n: i + 1,
    remaining: p.allowed ? p.remaining : null,
    blocked: p.allowed ? null : 0,
  }));

  return (
    <section>
      <h2 className="section-title">Simulator</h2>
      {!ruleName ? (
        <p className="mt-1 text-sm text-muted">Save the rule first; then you can preview changes here before saving them.</p>
      ) : (
        <>
          <p className="mt-1 mb-5 text-sm text-muted">Tries the unsaved algorithm and numbers with the real scripts. Nothing is saved.</p>
          <form
            className="flex flex-wrap items-center gap-2.5 text-sm text-muted"
            onSubmit={(e) => {
              e.preventDefault();
              void run();
            }}
          >
            <input aria-label="Requests" className="input w-18" inputMode="numeric" value={requests} onChange={(e) => setRequests(e.target.value)} />
            requests over
            <input aria-label="Seconds" className="input w-18" inputMode="numeric" value={overSeconds} onChange={(e) => setOverSeconds(e.target.value)} />
            seconds
            <div className="flex w-full gap-2.5">
              <Select
                className="min-w-0 flex-1"
                aria-label="Traffic shape"
                value={shape}
                onChange={setShape}
                options={[
                  { value: "UNIFORM", label: "Uniform" },
                  { value: "BURST_START", label: "Burst at start" },
                  { value: "BOUNDARY_ATTACK", label: "Boundary attack" },
                  { value: "RANDOM", label: "Random" },
                ]}
              />
              <button className="btn text-ink" disabled={running}>{running ? "Running…" : "Run"}</button>
            </div>
          </form>
          {error && <div className="mt-5"><ErrorNote>{error}</ErrorNote></div>}
          {result && (
            <div className="mt-8">
              <dl className="mb-8 flex gap-10">
                <Stat label="Allowed" value={String(result.allowed)} />
                <Stat label="Blocked" value={String(result.blocked)} />
                <Stat label="First block at" value={result.firstBlockAt ? `#${result.firstBlockAt}` : "–"} />
              </dl>
              <div className="mb-3 flex gap-5">
                <LegendKey series="allowed">Remaining after request</LegendKey>
                <LegendKey series="throttled">Blocked</LegendKey>
              </div>
              <div className="h-56">
                <ResponsiveContainer width="100%" height="100%">
                  <ComposedChart data={chart} margin={{ top: 5, right: 0, left: 0, bottom: 0 }}>
                    <CartesianGrid {...gridProps} />
                    <XAxis {...axisProps} dataKey="n" minTickGap={20} tickMargin={8} />
                    <YAxis {...axisProps} axisLine={false} width={36} allowDecimals={false} />
                    <Tooltip
                      isAnimationActive={false}
                      cursor={{ fill: "var(--subtle)" }}
                      content={({ active, label }) => {
                        const p = chart[Number(label) - 1];
                        if (!active || !p) return null;
                        const row = p.remaining === null
                          ? ({ series: "throttled", label: "Blocked", value: "" } as const)
                          : ({ series: "allowed", label: "Remaining", value: String(p.remaining) } as const);
                        return <ChartTooltip title={`Request ${p.n}`} rows={[row]} />;
                      }}
                    />
                    <Bar dataKey="remaining" fill="var(--allowed)" radius={[3, 3, 0, 0]} maxBarSize={20} isAnimationActive={false} />
                    <Scatter dataKey="blocked" fill="var(--throttled)" isAnimationActive={false} />
                  </ComposedChart>
                </ResponsiveContainer>
              </div>
            </div>
          )}
        </>
      )}
    </section>
  );
}

function Stat({ label, value }: { label: string; value: string }) {
  return (
    <div>
      <dt className="text-sm text-muted">{label}</dt>
      <dd className="mt-1 text-2xl font-semibold tracking-tight">{value}</dd>
    </div>
  );
}
