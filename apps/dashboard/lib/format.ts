import type { Algorithm } from "@throttlekit/contracts";

export function formatNumber(n: number, digits = 0): string {
  return n.toLocaleString("en-US", { maximumFractionDigits: digits, minimumFractionDigits: digits });
}

export function formatWindow(seconds: number): string {
  if (seconds % 3600 === 0) return `${seconds / 3600} h`;
  if (seconds % 60 === 0) return `${seconds / 60} min`;
  return `${seconds} s`;
}

export function formatTime(epochSeconds: number): string {
  return new Date(epochSeconds * 1000).toLocaleTimeString("en-GB", { hour12: false });
}

export function truncate(s: string, n = 14): string {
  return s.length > n ? `${s.slice(0, n)}…` : s;
}

/** The API's error body, or a generic message. */
export async function errorMessage(res: Response): Promise<string> {
  try {
    const body = (await res.json()) as { message?: string; error?: string };
    return body.message ?? body.error ?? `HTTP ${res.status}`;
  } catch {
    return `HTTP ${res.status}`;
  }
}

const ALGORITHM_LABELS: Record<Algorithm, string> = {
  SLIDING_WINDOW: "Sliding window counter",
  TOKEN_BUCKET: "Token bucket",
  LEAKY_BUCKET: "Leaky bucket",
  FIXED_WINDOW: "Fixed window",
};

export const ALGORITHMS = Object.entries(ALGORITHM_LABELS).map(([value, label]) => ({ value: value as Algorithm, label }));

export function formatAlgorithm(a: Algorithm): string {
  return ALGORITHM_LABELS[a];
}
