import path from "node:path";
import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  // Self-contained server bundle for the Docker image.
  output: "standalone",
  // Monorepo: trace files from the repo root so workspace packages are included.
  outputFileTracingRoot: path.join(import.meta.dirname, "../.."),
};

export default nextConfig;
