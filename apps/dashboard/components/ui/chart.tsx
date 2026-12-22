/** Shared Recharts styling, so every chart uses the same axes, grid and tooltip. */
export const axisProps = {
  stroke: "var(--line)",
  tick: { fill: "var(--muted)", fontSize: 12 },
  tickLine: false,
} as const;

export const gridProps = { stroke: "var(--line)", vertical: false } as const;

const COLORS = { allowed: "bg-allowed", throttled: "bg-throttled" };
type Series = keyof typeof COLORS;

export function LegendKey({ series, children }: { series: Series; children: React.ReactNode }) {
  return (
    <span className="inline-flex items-center gap-2 text-sm text-muted">
      <span aria-hidden="true" className={`size-2 rounded-full ${COLORS[series]}`} />
      {children}
    </span>
  );
}

export function ChartTooltip({ title, rows }: { title: string; rows: { series: Series; label: string; value: string }[] }) {
  return (
    <div className="min-w-36 rounded-md border border-line bg-raised px-3 py-2 text-sm shadow-md">
      <div className="mb-1 text-xs text-muted tabular-nums">{title}</div>
      {rows.map((r) => (
        <div key={r.label} className="flex items-center justify-between gap-5">
          <LegendKey series={r.series}>{r.label}</LegendKey>
          <span className="font-medium tabular-nums">{r.value}</span>
        </div>
      ))}
    </div>
  );
}
