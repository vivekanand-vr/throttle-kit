"use client";

import { useEffect, useMemo, useState } from "react";
import { Area, AreaChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { Select } from "@/components/ui/select";
import { formatNumber, formatTime, truncate } from "@/lib/format";

type Point = { ts: number; allowed: number; blocked: number };
type Summary = { allowedPerSec: number; blockedPerSec: number; degradedPerSec: number; p50Ms: number; p99Ms: number };
type Top = { identity: string; rule: string; blocked: number; share: number };
type Health = { limiter: string; redis: string; circuit: string | null; aggregator: string };
type Tick = { ts: number; allowed: number; blocked: number };

const WINDOW_SECONDS = 15 * 60;

async function getJson<T>(url: string): Promise<T | null> {
  try {
    const res = await fetch(url, { cache: "no-store" });
    return res.ok ? ((await res.json()) as T) : null;
  } catch {
    return null;
  }
}

/** Polls `url` every `ms` and returns the latest successful result. */
function usePolling<T>(url: string, ms: number): T | null {
  const [data, setData] = useState<T | null>(null);
  useEffect(() => {
    let alive = true;
    const load = async () => {
      const next = await getJson<T>(url);
      if (alive && next !== null) setData(next);
    };
    void load();
    const timer = setInterval(load, ms);
    return () => {
      alive = false;
      clearInterval(timer);
    };
  }, [url, ms]);
  return data;
}

export function LiveDashboard() {
  const [points, setPoints] = useState<Point[]>([]);
  const [connected, setConnected] = useState(false);
  const [ruleFilter, setRuleFilter] = useState("");

  const summary = usePolling<Summary>("/api/stats/summary?window=10s", 5_000);
  const latency = usePolling<Summary>("/api/stats/summary?window=60s", 5_000);
  const health = usePolling<Health>("/api/health", 10_000);
  const topUrl = `/api/stats/top-throttled?limit=8${ruleFilter ? `&ruleId=${encodeURIComponent(ruleFilter)}` : ""}`;
  const top = usePolling<Top[]>(topUrl, 5_000);

  // History first, then one point per second from the SSE feed.
  useEffect(() => {
    let source: EventSource | undefined;
    let cancelled = false;
    void (async () => {
      const history = await getJson<{ ts: number; allowedPerSec: number; blockedPerSec: number }[]>(
        `/api/stats/timeseries?window=${WINDOW_SECONDS}s&step=1s`,
      );
      if (cancelled) return;
      if (history) setPoints(history.map((p) => ({ ts: p.ts, allowed: p.allowedPerSec, blocked: p.blockedPerSec })));
      source = new EventSource("/api/stream");
      source.onopen = () => setConnected(true);
      source.onerror = () => setConnected(false);
      source.addEventListener("tick", (e) => {
        const t = JSON.parse((e as MessageEvent<string>).data) as Tick;
        setPoints((prev) => {
          if (prev.length > 0 && prev[prev.length - 1]!.ts >= t.ts) return prev;
          const next = [...prev, { ts: t.ts, allowed: t.allowed, blocked: t.blocked }];
          return next.length > WINDOW_SECONDS ? next.slice(next.length - WINDOW_SECONDS) : next;
        });
      });
    })();
    return () => {
      cancelled = true;
      source?.close();
    };
  }, []);

  const rules = useMemo(() => [...new Set((top ?? []).map((t) => t.rule))].sort(), [top]);

  return (
    <div className="space-y-5">
      <div className="flex items-center justify-between">
        <h1 className="text-2xl font-semibold tracking-tight">Live traffic</h1>
        <div className="flex gap-2">
          <HealthPill label="Limiter" value={health?.limiter} />
          <HealthPill label="Redis" value={health?.redis} />
          <HealthPill label="Circuit" value={health?.circuit ? health.circuit.toLowerCase() : undefined} okValue="closed" />
          <HealthPill label="Aggregator" value={health?.aggregator} />
        </div>
      </div>

      <div className="grid grid-cols-1 gap-4 lg:grid-cols-[1fr_280px]">
        <div className="card">
          <div className="card-title flex items-center justify-between">
            <span>Decisions per second · last 15 min</span>
            <span className={connected ? "pill pill-ok" : "pill pill-warn"}>{connected ? "● live" : "○ reconnecting"}</span>
          </div>
          <div className="h-72">
            <ResponsiveContainer width="100%" height="100%">
              <AreaChart data={points} margin={{ top: 5, right: 10, left: 0, bottom: 0 }}>
                <CartesianGrid stroke="rgba(255,255,255,0.06)" vertical={false} />
                <XAxis dataKey="ts" tickFormatter={formatTime} minTickGap={60} stroke="rgba(255,255,255,0.4)" fontSize={11} />
                <YAxis stroke="rgba(255,255,255,0.4)" fontSize={11} width={48} />
                <Tooltip
                  contentStyle={{ background: "#050a07", border: "1px solid rgba(255,255,255,0.15)" }}
                  labelFormatter={(v) => formatTime(Number(v))}
                />
                <Legend wrapperStyle={{ fontSize: 12 }} />
                <Area type="monotone" dataKey="allowed" name="allowed" stroke="#39ff14" fill="#39ff14" fillOpacity={0.2} isAnimationActive={false} />
                <Area type="monotone" dataKey="blocked" name="throttled" stroke="#f87171" fill="#f87171" fillOpacity={0.25} isAnimationActive={false} />
              </AreaChart>
            </ResponsiveContainer>
          </div>
        </div>

        <div className="grid gap-4">
          <Tile title="Allowed" value={summary ? formatNumber(summary.allowedPerSec) : "–"} unit="/s" />
          <Tile title="Throttled" value={summary ? formatNumber(summary.blockedPerSec) : "–"} unit="/s" tone="red" />
          <Tile
            title="Decision latency (60 s)"
            value={latency ? `${formatNumber(latency.p50Ms, 2)} / ${formatNumber(latency.p99Ms, 2)}` : "–"}
            unit="ms p50 / p99"
          />
          {summary && summary.degradedPerSec > 0 && (
            <Tile title="Degraded (failure policy)" value={formatNumber(summary.degradedPerSec)} unit="/s" tone="amber" />
          )}
        </div>
      </div>

      <div className="card">
        <div className="card-title flex items-center justify-between">
          <span>Top throttled clients · last 15 min</span>
          <Select
            small
            className="w-44 normal-case tracking-normal"
            aria-label="Filter by rule"
            value={ruleFilter}
            onChange={setRuleFilter}
            options={[{ value: "", label: "All rules" }, ...rules.map((r) => ({ value: r, label: r }))]}
          />
        </div>
        {top && top.length > 0 ? (
          <table className="table">
            <thead>
              <tr><th>Identity</th><th>Rule</th><th className="w-1/3">Blocked</th><th>Share</th></tr>
            </thead>
            <tbody>
              {top.map((t) => (
                <tr key={`${t.rule}/${t.identity}`}>
                  <td className="font-mono text-xs" title={t.identity}>{truncate(t.identity, 24)}</td>
                  <td>{t.rule}</td>
                  <td>
                    <div className="flex items-center gap-2">
                      <div className="h-1.5 rounded bg-red-400" style={{ width: `${Math.max(4, t.share * 100)}%` }} />
                      <span>{formatNumber(t.blocked)}</span>
                    </div>
                  </td>
                  <td>{formatNumber(t.share * 100)}%</td>
                </tr>
              ))}
            </tbody>
          </table>
        ) : (
          <p className="text-sm text-white/50">Nobody has been throttled in the last 15 minutes.</p>
        )}
      </div>
    </div>
  );
}

function Tile({ title, value, unit, tone }: { title: string; value: string; unit: string; tone?: "red" | "amber" }) {
  const color = tone === "red" ? "text-red-400" : tone === "amber" ? "text-amber-400" : "";
  return (
    <div className="card">
      <div className="card-title">{title}</div>
      <div className={`text-2xl font-semibold ${color}`}>
        {value} <span className="text-sm font-normal text-white/50">{unit}</span>
      </div>
    </div>
  );
}

function HealthPill({ label, value, okValue = "ok" }: { label: string; value?: string; okValue?: string }) {
  const tone = value === undefined || value === "unknown" ? "pill-warn" : value === okValue ? "pill-ok" : "pill-bad";
  return <span className={`pill ${tone}`}>● {label}{value && value !== okValue ? `: ${value}` : ""}</span>;
}
