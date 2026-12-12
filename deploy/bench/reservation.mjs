// Experiment: SDK-side token reservation (docs/notes/benchmarks.md, docs/PRODUCT.md §20 Phase 8).
//
// Instead of one /v1/check per request, an app node takes `batch` tokens at once (cost = batch) and
// spends them locally. Fewer limiter calls and near-zero latency, but tokens sit in node-local stock,
// so the cluster admits fewer requests than the limit allows (and some nodes run dry while others hold
// tokens). This measures both sides against the per-request baseline (batch = 1).
//
//   node deploy/bench/reservation.mjs                 # limiter on :8080, ADMIN and CHECK keys from env
//   BASE_URL=http://localhost:18080 ADMIN_KEY=... CHECK_KEY=... node deploy/bench/reservation.mjs
//
// Creates (or reuses) the rule "bench-reservation": TOKEN_BUCKET, 100 per 10 s (10 tokens/s, burst 100).
// Load: NODES app nodes, each getting RATE requests/s for one shared identity, for SECONDS.
// No dependencies: Node 18+ (global fetch).

const BASE_URL = process.env.BASE_URL || "http://localhost:8080";
const ADMIN_KEY = process.env.ADMIN_KEY || "tk_dev_admin_change_me";
const CHECK_KEY = process.env.CHECK_KEY || "tk_dev_check_change_me";
const NODES = Number(process.env.NODES || 8);
const RATE = Number(process.env.RATE || 5);
const SECONDS = Number(process.env.SECONDS || 30);
const BATCHES = (process.env.BATCHES || "1,5,10,25").split(",").map(Number);
const RULE = "bench-reservation";
const LIMIT = 100;
const WINDOW_S = 10;

async function ensureRule() {
  const headers = { Authorization: `Bearer ${ADMIN_KEY}`, "Content-Type": "application/json" };
  const existing = await fetch(`${BASE_URL}/v1/rules/${RULE}`, { headers });
  if (existing.status === 200) return;
  const res = await fetch(`${BASE_URL}/v1/rules`, {
    method: "POST",
    headers,
    body: JSON.stringify({ name: RULE, algorithm: "TOKEN_BUCKET", limitCount: LIMIT, windowSeconds: WINDOW_S,
      failureMode: "FAIL_OPEN", description: "reservation experiment (deploy/bench/reservation.mjs)" }),
  });
  if (res.status !== 201) throw new Error(`could not create rule: ${res.status} ${await res.text()}`);
}

async function check(identity, cost) {
  const started = performance.now();
  const res = await fetch(`${BASE_URL}/v1/check`, {
    method: "POST",
    headers: { Authorization: `Bearer ${CHECK_KEY}`, "Content-Type": "application/json" },
    body: JSON.stringify({ ruleId: RULE, identity, cost }),
  });
  const body = await res.json();
  if (res.status !== 200) throw new Error(`check failed: ${res.status} ${JSON.stringify(body)}`);
  return { ...body, ms: performance.now() - started };
}

/** One app node. batch = 1 is today's SDK: one limiter call per request. */
function appNode(identity, batch, stats) {
  let stock = 0;           // reserved tokens not spent yet
  let blockedUntil = 0;    // after a denied reservation, deny locally until retryAfterMs has passed
  let inFlight = null;     // one reservation at a time per node

  async function decide() {
    const started = performance.now();
    if (stock > 0) {
      stock--;
      return record(true, started);
    }
    if (batch > 1 && Date.now() < blockedUntil) {
      return record(false, started);
    }
    if (batch === 1) {
      stats.calls++;
      const decision = await check(identity, 1);
      return record(decision.allowed, started);
    }
    // Requests that arrive while a reservation is in flight wait for it instead of starting another.
    if (!inFlight) {
      stats.calls++;
      inFlight = check(identity, batch).then((decision) => {
        if (decision.allowed) stock += batch;
        else blockedUntil = Date.now() + decision.retryAfterMs;
      }).finally(() => { inFlight = null; });
    }
    await inFlight;
    if (stock > 0) {
      stock--;
      return record(true, started);
    }
    return record(false, started);
  }

  function record(allowed, started) {
    stats[allowed ? "allowed" : "blocked"]++;
    stats.latencies.push(performance.now() - started);
  }

  return { decide, stock: () => stock };
}

async function run(batch) {
  const identity = `resv-${batch}-${Date.now()}`;
  const stats = { allowed: 0, blocked: 0, calls: 0, latencies: [] };
  const nodes = Array.from({ length: NODES }, () => appNode(identity, batch, stats));
  const pending = [];
  const end = Date.now() + SECONDS * 1000;
  const timers = nodes.map((node) => setInterval(() => {
    if (Date.now() < end) pending.push(node.decide());
  }, 1000 / RATE));
  await new Promise((resolve) => setTimeout(resolve, SECONDS * 1000));
  timers.forEach(clearInterval);
  await Promise.all(pending);

  const stranded = nodes.reduce((sum, node) => sum + node.stock(), 0);
  stats.latencies.sort((a, b) => a - b);
  const q = (p) => stats.latencies[Math.min(stats.latencies.length - 1, Math.floor(p * stats.latencies.length))];
  return { batch, ...stats, stranded, p50: q(0.5), p99: q(0.99), latencies: undefined };
}

await ensureRule();
const ideal = LIMIT + Math.floor(SECONDS * (LIMIT / WINDOW_S)); // burst + refill over the run
console.log(`${NODES} nodes x ${RATE} req/s for ${SECONDS}s against ${LIMIT} per ${WINDOW_S}s (ideal ~${ideal} allowed)`);
console.log("batch  requests  allowed  vs batch=1  limiter calls  calls/request  stranded  p50 ms  p99 ms");
let baseline;
for (const batch of BATCHES) {
  const r = await run(batch);
  baseline ??= r.allowed;
  const requests = r.allowed + r.blocked;
  console.log([
    String(batch).padStart(5), String(requests).padStart(9), String(r.allowed).padStart(8),
    `${(((r.allowed - baseline) / baseline) * 100).toFixed(1)}%`.padStart(11),
    String(r.calls).padStart(14), (r.calls / requests).toFixed(3).padStart(14),
    String(r.stranded).padStart(9), r.p50.toFixed(2).padStart(7), r.p99.toFixed(2).padStart(7),
  ].join(" "));
  await new Promise((resolve) => setTimeout(resolve, 1000));
}
