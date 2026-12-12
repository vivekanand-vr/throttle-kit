import { defineConfig } from "tsup";

export default defineConfig({
  entry: ["src/index.ts"],
  format: ["esm", "cjs"],
  // Inline contract types (tsconfig "paths" points at contracts source) so consumers
  // never need the private @throttlekit/contracts package.
  dts: true,
  sourcemap: true,
  clean: true,
  target: "node22",
});
