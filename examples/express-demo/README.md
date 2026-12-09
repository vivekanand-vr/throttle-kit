# Express demo

A plain Express app protected by `@yourscope/throttlekit-node` with one middleware.

```bash
# 1. ThrottleKit running (see the root README), with a rule and a CHECK key:
curl -X POST localhost:8080/v1/rules -H "Authorization: Bearer $TK_ADMIN_KEY" -H "Content-Type: application/json" \
  -d '{"name":"public-api-default","algorithm":"SLIDING_WINDOW","limitCount":5,"windowSeconds":60,"failureMode":"FAIL_OPEN"}'
curl -X POST localhost:8080/v1/keys -H "Authorization: Bearer $TK_ADMIN_KEY" -H "Content-Type: application/json" \
  -d '{"name":"express-demo","scope":"CHECK"}'          # copy "key" from the response

# 2. Run the demo
THROTTLEKIT_KEY=<that key> pnpm --filter @throttlekit/express-demo dev

# 3. The 6th request in a minute gets 429
for i in $(seq 6); do curl -s -o /dev/null -w "%{http_code}\n" -H "x-api-key: alice" localhost:3002/orders; done
```

| Env | Default |
|---|---|
| `THROTTLEKIT_URL` | `http://localhost:8080` |
| `THROTTLEKIT_KEY` | `tk_dev_check_change_me` |
| `THROTTLEKIT_RULE` | `public-api-default` |
| `EXPRESS_DEMO_PORT` | `3002` |
