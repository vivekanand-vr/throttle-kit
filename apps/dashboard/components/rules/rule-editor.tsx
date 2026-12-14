"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import type { Algorithm, FailureMode, Rule, RuleOverride, SimulateResponse } from "@throttlekit/contracts";
import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { Select } from "@/components/ui/select";
import { errorMessage } from "@/lib/format";

const ALGORITHMS: { value: Algorithm; label: string }[] = [
  { value: "SLIDING_WINDOW", label: "Sliding window counter" },
  { value: "TOKEN_BUCKET", label: "Token bucket" },
  { value: "LEAKY_BUCKET", label: "Leaky bucket" },
  { value: "FIXED_WINDOW", label: "Fixed window" },
];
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
    <div className="grid grid-cols-1 gap-5 lg:grid-cols-2">
      <div className="card space-y-4">
        <div className="card-title">{isNew ? "Create rule" : `Edit rule · v${rule.version}`}</div>
        <Field label="Name">
          <input className="input w-full font-mono" value={form.name} disabled={!isNew}
            onChange={(e) => set("name", e.target.value)} placeholder="payments-strict" />
        </Field>
        <Field label="Description">
          <input className="input w-full" value={form.description} onChange={(e) => set("description", e.target.value)} />
        </Field>
        <Field label="Algorithm">
          <Select
            className="w-full"
            aria-label="Algorithm"
            value={form.algorithm}
            onChange={(v) => set("algorithm", v)}
            options={ALGORITHMS.map((a) => ({ value: a.value, label: a.label }))}
          />
        </Field>
        <Field label="Limit">
          <div className="flex items-center gap-2 text-sm">
            <input className="input w-24" inputMode="numeric" value={form.limitCount} onChange={(e) => set("limitCount", e.target.value)} />
            <span className="text-white/60">requests per</span>
            <input className="input w-24" inputMode="numeric" value={form.windowSeconds} onChange={(e) => set("windowSeconds", e.target.value)} />
            <span className="text-white/60">seconds</span>
          </div>
        </Field>
        {usesBurst(form.algorithm) && (
          <Field label="Burst">
            <div className="flex items-center gap-2 text-sm">
              <input className="input w-24" inputMode="numeric" value={form.burst} placeholder="= limit" onChange={(e) => set("burst", e.target.value)} />
              <span className="text-white/50">bucket capacity; empty = the limit</span>
            </div>
          </Field>
        )}
        <Field label="On Redis failure">
          <div className="flex gap-2">
            {(["FAIL_OPEN", "FAIL_CLOSED"] as FailureMode[]).map((m) => (
              <button key={m} type="button" className={`btn ${form.failureMode === m ? "btn-primary" : ""}`} onClick={() => set("failureMode", m)}>
                {m === "FAIL_OPEN" ? "Fail-open (limit locally)" : "Fail-closed (block)"}
              </button>
            ))}
          </div>
        </Field>
        <Field label="Enabled">
          <input type="checkbox" checked={form.enabled} onChange={(e) => set("enabled", e.target.checked)} />
        </Field>
        <Field label="Overrides">
          <div className="space-y-2">
            {form.overrides.map((o, i) => (
              <div key={i} className="flex items-center gap-2 text-sm">
                <input className="input w-44 font-mono" placeholder="tier:enterprise" value={o.match}
                  onChange={(e) => set("overrides", form.overrides.map((x, j) => (j === i ? { ...x, match: e.target.value } : x)))} />
                <input className="input w-20" value={o.limitCount}
                  onChange={(e) => set("overrides", form.overrides.map((x, j) => (j === i ? { ...x, limitCount: e.target.value } : x)))} />
                <span className="text-white/50">/</span>
                <input className="input w-20" value={o.windowSeconds}
                  onChange={(e) => set("overrides", form.overrides.map((x, j) => (j === i ? { ...x, windowSeconds: e.target.value } : x)))} />
                <span className="text-white/50">s</span>
                <button type="button" className="text-white/50 hover:text-red-400" onClick={() => set("overrides", form.overrides.filter((_, j) => j !== i))}>✕</button>
              </div>
            ))}
            <button type="button" className="btn" onClick={() => set("overrides", [...form.overrides, { match: "tier:", limitCount: form.limitCount, windowSeconds: form.windowSeconds, burst: "" }])}>
              + Add override
            </button>
            <p className="text-xs text-white/40">Match <code>key:&lt;identity&gt;</code> or <code>tier:&lt;tier&gt;</code>. Identity overrides win over tier overrides.</p>
          </div>
        </Field>
        {error && <p className="rounded-lg bg-red-500/10 p-3 text-sm text-red-400">{error}</p>}
        <div className="flex justify-between pt-2">
          <div>{!isNew && <button className="btn btn-danger" onClick={remove}>Delete</button>}</div>
          <div className="flex gap-2">
            <Link href="/rules" className="btn">Cancel</Link>
            <button className="btn btn-primary" onClick={save} disabled={saving}>{saving ? "Saving…" : "Save rule"}</button>
          </div>
        </div>
      </div>
      <Simulator ruleName={rule?.name} draft={{
        algorithm: form.algorithm,
        limitCount: num(form.limitCount),
        windowSeconds: num(form.windowSeconds),
        burst: usesBurst(form.algorithm) ? num(form.burst) : null,
      }} />
    </div>
  );
}

function Field({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <label className="grid grid-cols-[140px_1fr] items-start gap-3">
      <span className="pt-2 text-sm text-white/60">{label}</span>
      <div>{children}</div>
    </label>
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

  const chart = (result?.timeline ?? []).map((p, i) => ({
    n: i + 1,
    remaining: p.allowed ? p.remaining : 0,
    blocked: p.allowed ? 0 : 1,
  }));

  return (
    <div className="card space-y-4">
      <div className="card-title">Simulator · real scripts, synthetic time, nothing saved</div>
      {!ruleName ? (
        <p className="text-sm text-white/50">Save the rule first; then you can preview changes here before saving them.</p>
      ) : (
        <>
          <div className="flex flex-wrap items-center gap-2 text-sm">
            <span className="text-white/60">Send</span>
            <input className="input w-20" value={requests} onChange={(e) => setRequests(e.target.value)} />
            <span className="text-white/60">requests over</span>
            <input className="input w-20" value={overSeconds} onChange={(e) => setOverSeconds(e.target.value)} />
            <span className="text-white/60">s</span>
            <Select
              className="w-48"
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
            <button className="btn btn-primary" onClick={run} disabled={running}>{running ? "Running…" : "Run"}</button>
          </div>
          <p className="text-xs text-white/40">Uses the form&apos;s current (unsaved) algorithm and numbers.</p>
          {error && <p className="rounded-lg bg-red-500/10 p-3 text-sm text-red-400">{error}</p>}
          {result && (
            <>
              <div className="h-56">
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart data={chart} margin={{ top: 5, right: 5, left: 0, bottom: 0 }}>
                    <CartesianGrid stroke="rgba(255,255,255,0.06)" vertical={false} />
                    <XAxis dataKey="n" stroke="rgba(255,255,255,0.4)" fontSize={11} minTickGap={20} />
                    <YAxis stroke="rgba(255,255,255,0.4)" fontSize={11} width={36} />
                    <Tooltip contentStyle={{ background: "#050a07", border: "1px solid rgba(255,255,255,0.15)" }} />
                    <Bar dataKey="remaining" name="remaining (allowed)" fill="#39ff14" isAnimationActive={false} />
                    <Bar dataKey="blocked" name="blocked" fill="#f87171" isAnimationActive={false} />
                  </BarChart>
                </ResponsiveContainer>
              </div>
              <div className="grid grid-cols-3 gap-3">
                <Stat label="Allowed" value={String(result.allowed)} tone="text-green-400" />
                <Stat label="Blocked" value={String(result.blocked)} tone="text-red-400" />
                <Stat label="First block at" value={result.firstBlockAt ? `#${result.firstBlockAt}` : "–"} />
              </div>
            </>
          )}
        </>
      )}
    </div>
  );
}

function Stat({ label, value, tone = "" }: { label: string; value: string; tone?: string }) {
  return (
    <div className="rounded-lg border border-white/10 p-3">
      <div className="text-xs text-white/50">{label}</div>
      <div className={`text-2xl font-semibold ${tone}`}>{value}</div>
    </div>
  );
}
