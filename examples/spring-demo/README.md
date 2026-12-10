# Spring demo

A plain Spring Boot app protected by `throttlekit-spring-boot-starter`: one dependency, one annotation.

```bash
# 1. ThrottleKit running (see the root README), with a rule and a CHECK key:
curl -X POST localhost:8080/v1/rules -H "Authorization: Bearer $TK_ADMIN_KEY" -H "Content-Type: application/json" \
  -d '{"name":"payments-strict","algorithm":"TOKEN_BUCKET","limitCount":5,"windowSeconds":60,"failureMode":"FAIL_CLOSED"}'
curl -X POST localhost:8080/v1/keys -H "Authorization: Bearer $TK_ADMIN_KEY" -H "Content-Type: application/json" \
  -d '{"name":"spring-demo","scope":"CHECK"}'          # copy "key" from the response

# 2. Run the demo (port 8082)
THROTTLEKIT_KEY=<that key> ./mvnw -pl examples/spring-demo -am spring-boot:run

# 3. The 6th payment in a minute gets 429
for i in $(seq 6); do curl -s -o /dev/null -w "%{http_code}\n" -X POST localhost:8082/payments \
  -H "X-Api-Key: alice" -H "Content-Type: application/json" -d '{"amount":10}'; done
```

| Env | Default |
|---|---|
| `THROTTLEKIT_URL` | `http://localhost:8080` |
| `THROTTLEKIT_KEY` | `tk_dev_check_change_me` |
