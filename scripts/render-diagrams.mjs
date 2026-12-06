#!/usr/bin/env node
// Renders docs/diagrams/src/* to docs/diagrams/*.png
//   *.mmd  → Mermaid CLI (uses your installed Chrome; no Chromium download)
//   *.html → headless Chrome screenshot (size from <meta name="size" content="WxH">)
//
// Usage:  pnpm docs:diagrams            (all)
//         pnpm docs:diagrams roadmap    (only sources whose name contains "roadmap")
// Env:    CHROME_PATH=/path/to/chrome   (auto-detected otherwise)
//         MMDC=/path/to/mmdc            (defaults to `npx -y @mermaid-js/mermaid-cli@12.2.0`)
import { execFileSync, spawnSync } from "node:child_process";
import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const srcDir = path.join(root, "docs", "diagrams", "src");
const outDir = path.join(root, "docs", "diagrams");
const mermaidConfig = path.join(outDir, "mermaid.config.json");
const filter = process.argv[2] ?? "";
const isWin = process.platform === "win32";

function findChrome() {
  if (process.env.CHROME_PATH) return process.env.CHROME_PATH;
  const candidates = {
    win32: [
      "C:/Program Files/Google/Chrome/Application/chrome.exe",
      "C:/Program Files (x86)/Google/Chrome/Application/chrome.exe",
      "C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe",
      "C:/Program Files/Microsoft/Edge/Application/msedge.exe",
    ],
    darwin: [
      "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
      "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
    ],
    linux: ["/usr/bin/google-chrome", "/usr/bin/chromium", "/usr/bin/chromium-browser"],
  }[process.platform] ?? [];
  const found = candidates.find((p) => existsSync(p));
  if (!found) throw new Error("Chrome/Edge not found. Set CHROME_PATH.");
  return found;
}

const chrome = findChrome();
const work = mkdtempSync(path.join(tmpdir(), "tk-diagrams-"));
const puppeteerConfig = path.join(work, "puppeteer.json");
writeFileSync(puppeteerConfig, JSON.stringify({ executablePath: chrome, headless: "new", args: ["--no-sandbox"] }));

const sources = readdirSync(srcDir)
  .filter((f) => /\.(mmd|html)$/.test(f) && f.includes(filter))
  .sort();

let failed = 0;
for (const file of sources) {
  const name = file.replace(/\.(mmd|html)$/, "");
  const input = path.join(srcDir, file);
  const output = path.join(outDir, `${name}.png`);
  process.stdout.write(`• ${file} → docs/diagrams/${name}.png ... `);
  try {
    if (file.endsWith(".mmd")) renderMermaid(input, output);
    else renderHtml(input, output);
    console.log("ok");
  } catch (err) {
    failed++;
    console.log("FAILED");
    console.error(String(err?.stderr ?? err?.message ?? err));
  }
}
process.exit(failed ? 1 : 0);

function renderMermaid(input, output) {
  const args = ["-i", input, "-o", output, "-c", mermaidConfig, "-p", puppeteerConfig, "-b", "white", "-s", "2", "-q"];
  const env = { ...process.env, PUPPETEER_SKIP_DOWNLOAD: "1" };
  if (process.env.MMDC) {
    execFileSync(process.env.MMDC, args, { env, stdio: "pipe", shell: isWin });
  } else {
    execFileSync("npx", ["-y", "@mermaid-js/mermaid-cli@12.2.0", ...args], { env, stdio: "pipe", shell: isWin });
  }
}

function renderHtml(input, output) {
  const html = readFileSync(input, "utf8");
  const size = /<meta\s+name="size"\s+content="(\d+)x(\d+)"/.exec(html);
  const [w, h] = size ? [size[1], size[2]] : ["1400", "800"];
  rmSync(output, { force: true });
  const res = spawnSync(chrome, [
    "--headless=new",
    "--disable-gpu",
    "--hide-scrollbars",
    "--no-first-run",
    "--force-device-scale-factor=2",
    `--user-data-dir=${path.join(work, "profile")}`,
    `--window-size=${w},${h}`,
    `--screenshot=${output}`,
    pathToFileURL(input).href,
  ], { stdio: "pipe" });
  if (!existsSync(output) || res.status !== 0 && res.status !== null) {
    throw new Error(`chrome exited ${res.status}: ${res.stderr}`);
  }
}
