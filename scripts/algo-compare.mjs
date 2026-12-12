#!/usr/bin/env node
// Builds docs/diagrams/src/algo-compare.html from REAL simulator runs: the same traffic fed to all four algorithms
// through POST /v1/rules/{name}/simulate (real Lua scripts, synthetic time). Then `pnpm docs:diagrams algo-compare`
// renders it to docs/diagrams/algo-compare.png.
//
//   LIMITER_URL=http://localhost:8080 ADMIN_KEY=tk_dev_admin_change_me RULE=public-api node scripts/algo-compare.mjs
//
// Any existing rule works: the simulator only uses it as the base for the draft.
import { writeFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const base = process.env.LIMITER_URL ?? "http://localhost:8080";
const key = process.env.ADMIN_KEY ?? "tk_dev_admin_change_me";
const rule = process.env.RULE ?? "public-api";
const out = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../docs/diagrams/src/algo-compare.html");

const ALGORITHMS = [
  ["FIXED_WINDOW", "Fixed window"],
  ["SLIDING_WINDOW", "Sliding window"],
  ["TOKEN_BUCKET", "Token bucket"],
  ["LEAKY_BUCKET", "Leaky bucket"],
];
const SHAPES = [
  ["UNIFORM", "Steady: 3 per second", "30 requests over 10 s"],
  ["BURST_START", "Burst: all at once", "30 requests at the start"],
  ["BOUNDARY_ATTACK", "Boundary attack", "just before and just after a window edge"],
];
const LIMIT = 10;
const WINDOW = 10;

async function simulate(algorithm, shape) {
  const res = await fetch(`${base}/v1/rules/${rule}/simulate`, {
    method: "POST",
    headers: { authorization: `Bearer ${key}`, "content-type": "application/json" },
    body: JSON.stringify({
      draft: { algorithm, limitCount: LIMIT, windowSeconds: WINDOW },
      pattern: { shape, requests: 30, overSeconds: 10 },
    }),
  });
  if (!res.ok) throw new Error(`simulate ${algorithm}/${shape}: ${res.status} ${await res.text()}`);
  return res.json();
}

const PW = 340, PH = 190, GAP = 16, LEFT = 270, TOP = 78, ROW = PH + 74;
const width = LEFT + ALGORITHMS.length * (PW + GAP) + 24;
const height = TOP + SHAPES.length * ROW + 40;

function panel(result, x, y) {
  const t = result.timeline;
  const t0 = t[0].tMs, t1 = t[t.length - 1].tMs;
  const span = Math.max(1, t1 - t0);
  const px = (ms) => x + 34 + ((ms - t0) / span) * (PW - 48);
  const py = (n) => y + PH - 26 - (n / 30) * (PH - 46);
  let cumulative = 0;
  const pts = [`${px(t0).toFixed(1)},${py(0).toFixed(1)}`];
  let ticks = "";
  for (const p of t) {
    pts.push(`${px(p.tMs).toFixed(1)},${py(cumulative).toFixed(1)}`);
    if (p.allowed) cumulative++;
    else ticks += `<line x1="${px(p.tMs).toFixed(1)}" y1="${y + PH - 24}" x2="${px(p.tMs).toFixed(1)}" y2="${y + PH - 14}" stroke="#dc2626" stroke-width="2"/>`;
    pts.push(`${px(p.tMs).toFixed(1)},${py(cumulative).toFixed(1)}`);
  }
  return `
  <rect x="${x}" y="${y}" width="${PW}" height="${PH}" rx="10" fill="#f8fafc" stroke="#cbd5e1"/>
  <line x1="${x + 34}" y1="${py(LIMIT)}" x2="${x + PW - 14}" y2="${py(LIMIT)}" stroke="#16a34a" stroke-dasharray="5 4"/>
  <text x="${x + PW - 16}" y="${py(LIMIT) - 5}" text-anchor="end" font-size="11" fill="#16a34a">limit ${LIMIT}</text>
  <line x1="${x + 34}" y1="${y + PH - 26}" x2="${x + PW - 14}" y2="${y + PH - 26}" stroke="#475569"/>
  <line x1="${x + 34}" y1="${y + 14}" x2="${x + 34}" y2="${y + PH - 26}" stroke="#475569"/>
  <g font-size="11" fill="#475569" text-anchor="end"><text x="${x + 29}" y="${py(0) + 4}">0</text><text x="${x + 29}" y="${py(15) + 4}">15</text><text x="${x + 29}" y="${py(30) + 4}">30</text></g>
  <polyline points="${pts.join(" ")}" fill="none" stroke="#2563eb" stroke-width="2.5" stroke-linejoin="round"/>
  ${ticks}
  <text x="${x + 44}" y="${y + 28}" font-size="15" font-weight="600" fill="#0f172a">${result.allowed} allowed · ${result.blocked} blocked</text>`;
}

const results = {};
for (const [shape] of SHAPES) {
  for (const [algorithm] of ALGORITHMS) results[`${shape}/${algorithm}`] = await simulate(algorithm, shape);
}

let svg = "";
ALGORITHMS.forEach(([, label], c) => {
  svg += `<text x="${LEFT + c * (PW + GAP) + PW / 2}" y="${TOP - 20}" text-anchor="middle" font-size="19" font-weight="600">${label}</text>`;
});
SHAPES.forEach(([shape, title, sub], r) => {
  const y = TOP + r * ROW;
  svg += `<text x="12" y="${y + 56}" font-size="17" font-weight="600">${title.split(":")[0]}</text>`;
  svg += `<text x="12" y="${y + 80}" font-size="13" fill="#475569">${(title.split(":")[1] ?? "").trim()}</text>`;
  svg += `<text x="12" y="${y + 100}" font-size="13" fill="#475569">${sub}</text>`;
  ALGORITHMS.forEach(([algorithm], c) => {
    svg += panel(results[`${shape}/${algorithm}`], LEFT + c * (PW + GAP), y);
  });
});

const html = `<!doctype html><html><head><meta charset="utf-8"><meta name="size" content="${width + 72}x${height + 230}">
<link rel="stylesheet" href="_diagram.css"></head><body><div class="page">
<h1>The same traffic through all four algorithms (limit ${LIMIT} per ${WINDOW} s)</h1>
<svg width="${width}" height="${height}" viewBox="0 0 ${width} ${height}">${svg}</svg>
<div class="callout note" style="margin-top:10px;font-size:16px">
Blue line: requests allowed so far. Red ticks: blocked requests. Measured with the product's own simulator (real Lua scripts, synthetic time),
not drawn by hand. The fixed window lets <b>${results["BOUNDARY_ATTACK/FIXED_WINDOW"].allowed}</b> through the boundary attack; the sliding window, <b>${results["BOUNDARY_ATTACK/SLIDING_WINDOW"].allowed}</b>.
</div></div></body></html>
`;
writeFileSync(out, html);
console.log(`wrote ${path.relative(process.cwd(), out)}`);
for (const [k, v] of Object.entries(results)) console.log(k.padEnd(36), `allowed ${v.allowed}, blocked ${v.blocked}`);
