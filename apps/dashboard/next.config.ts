import path from "node:path";
import type { NextConfig } from "next";

// The dashboard holds an ADMIN key server-side: never let it be framed (clickjacking on "Revoke",
// "Delete rule"), sniffed or leak URLs to other sites (docs/PRODUCT.md §15).
const securityHeaders = [
  { key: "Content-Security-Policy", value: "frame-ancestors 'none'; base-uri 'self'; form-action 'self'; object-src 'none'" },
  { key: "X-Frame-Options", value: "DENY" },
  { key: "X-Content-Type-Options", value: "nosniff" },
  { key: "Referrer-Policy", value: "same-origin" },
  { key: "Permissions-Policy", value: "camera=(), microphone=(), geolocation=(), payment=()" },
];

// Development: use the repo-root .env (the same file the aggregator reads). Variables already set in the
// environment win; the file is absent in Docker builds, which is fine.
try {
  process.loadEnvFile(path.join(import.meta.dirname, "../../.env"));
} catch {
  // no .env
}

const nextConfig: NextConfig = {
  // Self-contained server bundle for the Docker image.
  output: "standalone",
  // Monorepo: trace files from the repo root so workspace packages are included.
  outputFileTracingRoot: path.join(import.meta.dirname, "../.."),
  poweredByHeader: false,
  async headers() {
    return [{ source: "/:path*", headers: securityHeaders }];
  },
};

export default nextConfig;
