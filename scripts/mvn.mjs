#!/usr/bin/env node
// Cross-platform Maven wrapper launcher so package.json scripts work on Windows (cmd) and Unix.
// Always runs from the repo root. Usage: node ../../scripts/mvn.mjs -pl apps/limiter-service -am package
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import path from "node:path";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const isWin = process.platform === "win32";
const wrapper = path.join(root, isWin ? "mvnw.cmd" : "mvnw");

// Development convenience: pass the repo-root .env (TK_BOOTSTRAP_ADMIN_KEY, DB_URL, ...) to Maven and so to
// spring-boot:run. Variables already set in the environment win.
const env = { ...process.env };
try {
  const saved = { ...process.env };
  process.loadEnvFile(path.join(root, ".env"));
  Object.assign(env, process.env, saved);
} catch {
  // no .env
}

const result = spawnSync(wrapper, process.argv.slice(2), {
  cwd: root,
  env,
  stdio: "inherit",
  shell: isWin,
});
process.exit(result.status ?? 1);
