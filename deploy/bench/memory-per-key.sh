#!/usr/bin/env bash
# Redis memory per rate-limit key, for each algorithm (docs/notes/benchmarks.md).
#
# Starts a throwaway Redis, runs the real Lua scripts for N distinct identities per algorithm through
# `redis-cli --pipe`, and reports used_memory growth per key plus MEMORY USAGE of sample keys.
#   deploy/bench/memory-per-key.sh            # 1,000,000 keys per algorithm
#   N=100000 deploy/bench/memory-per-key.sh
# Needs: docker, node. Uses port 16399 and a container named tk-bench-mem (removed at the end).
set -euo pipefail

N=${N:-1000000}
NAME=tk-bench-mem
LUA_DIR="$(cd "$(dirname "$0")/../../apps/limiter-service/src/main/resources/lua" && pwd)"
IMAGE=${IMAGE:-redis:7-alpine}

docker rm -f "$NAME" >/dev/null 2>&1 || true
docker run -d --name "$NAME" -p 16399:6379 "$IMAGE" >/dev/null
trap 'docker rm -f "$NAME" >/dev/null 2>&1 || true' EXIT
until docker exec "$NAME" redis-cli PING >/dev/null 2>&1; do sleep 0.2; done

# No -i here: inside the while-read loop below, a docker exec that reads stdin would swallow the loop's input.
rcli() { docker exec "$NAME" redis-cli "$@"; }
used() { rcli INFO memory | tr -d '\r' | awk -F: '$1=="used_memory"{print $2}'; }

echo "Redis: $(rcli INFO server | tr -d '\r' | awk -F: '$1=="redis_version"{print $2}'), $N keys per algorithm"
printf "%-15s %-24s %14s %14s %16s\n" algorithm identity bytes/key "MB per 1M" "MEMORY USAGE"

# algorithm  suffix  p1      p2        (same parameters the service sends: docs/PRODUCT.md §9.1)
while read -r algo suffix p1 p2; do
  for idkind in short hashed; do
    rcli FLUSHALL >/dev/null
    sha=$(docker exec -i "$NAME" redis-cli -x SCRIPT LOAD < "$LUA_DIR/$algo.lua" | tr -d '\r')
    before=$(used)
    # One EVALSHA per identity in RESP, at a fixed time so every call creates its key.
    node -e '
      const [sha, suffix, p1, p2, n, kind] = process.argv.slice(1);
      const crypto = require("node:crypto");
      const out = process.stdout;
      const resp = (args) => "*" + args.length + "\r\n" + args.map(a => "$" + Buffer.byteLength(a) + "\r\n" + a + "\r\n").join("");
      const now = String(Date.now());
      let buf = "";
      for (let i = 0; i < Number(n); i++) {
        const id = kind === "short" ? "user_" + i : "h:" + crypto.createHash("sha256").update("user_" + i).digest("hex");
        buf += resp(["EVALSHA", sha, "1", `rl:{9933b7e0-d8ca-478e-8653-2cfa3b1cdea2:${id}}:${suffix}`, p1, p2, "1", now]);
        if (buf.length > 1 << 20) { out.write(buf); buf = ""; }
      }
      out.write(buf);
    ' "$sha" "$suffix" "$p1" "$p2" "$N" "$idkind" | docker exec -i "$NAME" redis-cli --pipe >/dev/null
    after=$(used)
    keys=$(rcli DBSIZE | tr -d '\r')
    sample=$(rcli --raw RANDOMKEY | tr -d '\r')
    usage=$(rcli MEMORY USAGE "$sample" | tr -d '\r')
    per=$(( (after - before) / keys ))
    printf "%-15s %-24s %14s %14s %16s\n" "$algo" "$idkind ($keys keys)" "$per" "$(( per * 1000000 / 1048576 ))" "$usage"
  done
done <<'EOF'
token_bucket   tb 100 1.6666666666666667
sliding_window sw 100 60000
fixed_window   fw 100 60000
leaky_bucket   lb 100 1.6666666666666667
EOF
