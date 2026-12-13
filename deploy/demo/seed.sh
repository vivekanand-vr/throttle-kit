#!/usr/bin/env bash
# Creates the rules and keys that docs/DEMO.md uses, on a running limiter. Safe to run once on a fresh stack;
# a second run reports 409 for rules that already exist.
#   deploy/demo/seed.sh                                   # limiter on localhost:8080, dev admin key
#   LIMITER_URL=http://host:8080 ADMIN_KEY=... deploy/demo/seed.sh
# Writes the CHECK key to deploy/demo/.check-key (git-ignored) for k6 and the Express demo.
set -euo pipefail

B=${LIMITER_URL:-http://localhost:8080}
A="Authorization: Bearer ${ADMIN_KEY:-tk_dev_admin_change_me}"
J='Content-Type: application/json'
HERE="$(cd "$(dirname "$0")" && pwd)"

# Fail early with a useful message instead of creating nothing and saving a junk key.
status=$(curl -s -o /dev/null -w "%{http_code}" "$B/v1/rules" -H "$A" || true)
if [ "$status" = "401" ] || [ "$status" = "403" ]; then
  echo "The limiter at $B rejected the admin key (HTTP $status)." >&2
  echo "Start it with TK_BOOTSTRAP_ADMIN_KEY=tk_dev_admin_change_me (first start on an empty database only)," >&2
  echo "or pass the key you created: ADMIN_KEY=... deploy/demo/seed.sh" >&2
  exit 1
elif [ "$status" != "200" ]; then
  echo "Could not reach the limiter at $B (HTTP $status). Is it running?" >&2
  exit 1
fi

post() { curl -s -o /dev/null -w "%{http_code} " -X POST "$B$1" -H "$A" -H "$J" -d "$2"; }

echo -n "rules:  "
post /v1/rules '{"name":"public-api","description":"Public REST API, per API key. Enterprise customers get 10x.","algorithm":"SLIDING_WINDOW","limitCount":100,"windowSeconds":60,"failureMode":"FAIL_OPEN","overrides":[{"match":"tier:enterprise","limitCount":1000,"windowSeconds":60},{"match":"key:partner_acme","limitCount":500,"windowSeconds":60}]}'
post /v1/rules '{"name":"login","description":"Login attempts per IP address. Blocks when Redis is down.","algorithm":"SLIDING_WINDOW","limitCount":10,"windowSeconds":60,"failureMode":"FAIL_CLOSED"}'
post /v1/rules '{"name":"uploads","description":"File uploads: allows a burst of 40, then 20 per minute.","algorithm":"TOKEN_BUCKET","limitCount":20,"windowSeconds":60,"burst":40,"failureMode":"FAIL_OPEN"}'
post /v1/rules '{"name":"search","description":"Search endpoint: smooth 5 per second, small burst.","algorithm":"LEAKY_BUCKET","limitCount":50,"windowSeconds":10,"burst":10,"failureMode":"FAIL_OPEN"}'
post /v1/rules '{"name":"payments-webhook","description":"Inbound payment-provider webhooks, 30 per minute.","algorithm":"FIXED_WINDOW","limitCount":30,"windowSeconds":60,"failureMode":"FAIL_CLOSED"}'
echo

key() { curl -s -X POST "$B/v1/keys" -H "$A" -H "$J" -d "{\"name\":\"$1\",\"scope\":\"$2\"}"; }
field() { node -e 'console.log(JSON.parse(require("fs").readFileSync(0)).'"$1"')'; }

CHECK_KEY=$(key orders-service CHECK | field key)
key billing-service CHECK >/dev/null
OLD=$(key old-mobile-app CHECK | field id)
curl -s -o /dev/null -X POST "$B/v1/keys/$OLD/revoke" -H "$A"
echo "$CHECK_KEY" > "$HERE/.check-key"
echo "keys:   orders-service, billing-service (CHECK); old-mobile-app (revoked)"
echo "CHECK key for the demo saved to deploy/demo/.check-key (${CHECK_KEY:0:12}...)"
