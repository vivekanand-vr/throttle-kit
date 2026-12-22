"use client";

import { useEffect, useMemo, useState } from "react";
import type { Rule } from "@throttlekit/contracts";
import { Area, AreaChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { axisProps, ChartTooltip, gridProps, LegendKey } from "@/components/ui/chart";
import { PageHeader } from "@/components/ui/page-header";
import { Select } from "@/components/ui/select";
import { Status } from "@/components/ui/status";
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

  const allRules = usePolling<Rule[]>("/api/rules", 60_000);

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

  // Every rule stays selectable while a filter is on, even if it has no throttled clients right now.
  const rules = useMemo(
    () => [...new Set([...(allRules ?? []).map((r) => r.name), ...(top ?? []).map((t) => t.rule), ...(ruleFilter ? [ruleFilter] : [])])].sort(),
    [allRules, top, ruleFilter],
  );
  const noData = health?.aggregator === "down" ? "No data: the aggregator is unreachable." : "Loading…";

  return (
    <>
      <PageHeader title="Live traffic" actions={<HealthList health={health} />} />

      <dl className="grid grid-cols-2 gap-x-6 gap-y-6 sm:flex sm:flex-wrap sm:gap-x-14">
        <Figure label="Allowed" value={summary && formatNumber(summary.allowedPerSec)} unit="/s" />
        <Figure label="Throttled" value={summary && formatNumber(summary.blockedPerSec)} unit="/s" />
        <Figure label="Latency p50, 60 s" value={latency && formatNumber(latency.p50Ms, 2)} unit="ms" />
        <Figure label="Latency p99, 60 s" value={latency && formatNumber(latency.p99Ms, 2)} unit="ms" />
        {summary && summary.degradedPerSec > 0 && (
          <Figure label={<Status tone="warn">Degraded (failure policy)</Status>} value={formatNumber(summary.degradedPerSec)} unit="/s" />
        )}
      </dl>

      <section className="mt-12">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-x-6 gap-y-2">
          <h2 className="section-title">Decisions per second <span className="font-normal text-muted">last 15 min</span></h2>
          <div className="flex items-center gap-5 text-sm">
            <LegendKey series="allowed">Allowed</LegendKey>
            <LegendKey series="throttled">Throttled</LegendKey>
            <Status tone={connected ? "good" : "warn"}>{connected ? "Live" : "Reconnecting"}</Status>
          </div>
        </div>
        <div className="h-80">
          {points.length > 0 ? (
            <ResponsiveContainer width="100%" height="100%">
              <AreaChart data={points} margin={{ top: 5, right: 0, left: 0, bottom: 0 }}>
                <CartesianGrid {...gridProps} />
                <XAxis {...axisProps} dataKey="ts" tickFormatter={(v: number) => formatTime(v).slice(0, 5)} minTickGap={80} tickMargin={8} />
                <YAxis {...axisProps} axisLine={false} width={48} tickFormatter={(v: number) => formatNumber(v)} />
                <Tooltip
                  isAnimationActive={false}
                  cursor={{ stroke: "var(--control)" }}
                  content={({ active, payload }) => {
                    const p = payload?.[0]?.payload as Point | undefined;
                    return active && p ? (
                      <ChartTooltip
                        title={formatTime(p.ts)}
                        rows={[
                          { series: "allowed", label: "Allowed", value: formatNumber(p.allowed) },
                          { series: "throttled", label: "Throttled", value: formatNumber(p.blocked) },
                        ]}
                      />
                    ) : null;
                  }}
                />
                <Area type="monotone" dataKey="allowed" stroke="var(--allowed)" strokeWidth={1.5} fill="var(--allowed)" fillOpacity={0.08} isAnimationActive={false} />
                <Area type="monotone" dataKey="blocked" stroke="var(--throttled)" strokeWidth={1.5} fill="var(--throttled)" fillOpacity={0.08} isAnimationActive={false} />
              </AreaChart>
            </ResponsiveContainer>
          ) : (
            <p className="grid h-full place-items-center border-y border-line text-sm text-muted">{connected ? "Waiting for traffic…" : noData}</p>
          )}
        </div>
      </section>

      <section className="mt-12">
        <div className="mb-3 flex flex-wrap items-center justify-between gap-3">
          <h2 className="section-title">Top throttled clients <span className="font-normal text-muted">last 15 min</span></h2>
          <Select
            className="w-48"
            aria-label="Filter by rule"
            value={ruleFilter}
            onChange={setRuleFilter}
            options={[{ value: "", label: "All rules" }, ...rules.map((r) => ({ value: r, label: r }))]}
          />
        </div>
        {top && top.length > 0 ? (
          <div className="table-wrap">
            <table className="table">
              <thead>
                <tr><th>Identity</th><th>Rule</th><th className="num">Blocked</th><th className="w-1/3">Share</th></tr>
              </thead>
              <tbody>
                {top.map((t) => (
                  <tr key={`${t.rule}/${t.identity}`}>
                    <td className="font-mono text-[13px] whitespace-nowrap" title={t.identity}>{truncate(t.identity, 24)}</td>
                    <td className="whitespace-nowrap">{t.rule}</td>
                    <td className="num">{formatNumber(t.blocked)}</td>
                    <td>
                      <div className="flex items-center gap-3">
                        <span className="w-9 shrink-0 text-right">{formatNumber(t.share * 100)}%</span>
                        <div className="min-w-16 flex-1">
                          <div className="h-1.5 rounded-r-full bg-throttled" style={{ width: `${Math.max(1, t.share * 100)}%` }} />
                        </div>
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : (
          <p className="border-t border-line py-8 text-sm text-muted">
            {top ? "Nobody has been throttled in the last 15 minutes." : noData}
          </p>
        )}
      </section>
    </>
  );
}

function Figure({ label, value, unit }: { label: React.ReactNode; value: string | null; unit: string }) {
  return (
    <div>
      <dt className="text-sm text-muted">{label}</dt>
      <dd className="mt-1 text-3xl font-semibold tracking-tight">
        {value ?? "–"} <span className="text-base font-normal tracking-normal text-muted">{unit}</span>
      </dd>
    </div>
  );
}

function HealthList({ health }: { health: Health | null }) {
  const items: [string, string | null | undefined, string][] = [
    ["Limiter", health?.limiter, "ok"],
    ["Redis", health?.redis, "ok"],
    ["Circuit", health?.circuit?.toLowerCase(), "closed"],
    ["Aggregator", health?.aggregator, "ok"],
  ];
  return (
    <ul aria-label="Service health" className="flex flex-wrap gap-x-5 gap-y-1 pt-1.5 text-sm">
      {items.map(([label, value, ok]) => (
        <li key={label}>
          <Status tone={!value || value === "unknown" ? "warn" : value === ok ? "good" : "bad"}>
            {label} <span className="-ml-1 text-muted">{value ?? "unknown"}</span>
          </Status>
        </li>
      ))}
    </ul>
  );
}
