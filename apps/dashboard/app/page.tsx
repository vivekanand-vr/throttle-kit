import { Placeholder } from "@/components/placeholder";

export default function LivePage() {
  return (
    <Placeholder title="Live traffic" phase="Phase 7">
      <ul className="list-disc pl-6 text-sm text-white/70">
        <li>Allowed vs throttled chart (Recharts, fed by /api/stream SSE)</li>
        <li>Decisions/s, p50/p99 latency, Redis health</li>
        <li>Top throttled clients</li>
      </ul>
    </Placeholder>
  );
}
