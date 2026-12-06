# ThrottleKit: Benchmarks

Fill in during Phase 8. Methodology and scenarios: [PRODUCT.md §21](PRODUCT.md#21-benchmark-plan).

## Machine

| | |
|---|---|
| CPU | |
| RAM | |
| OS | |
| JDK / Node | |
| Redis / Postgres | |

## Results

| Scenario | Throughput | p50 | p99 | Notes |
|---|---|---|---|---|
| Single node, token bucket, 50k identities | ____/s | ____ ms | ____ ms | |
| Single node, sliding window, 50k identities | ____/s | ____ ms | ____ ms | |
| Single node, 1 hot identity | ____/s | ____ ms | ____ ms | |
| 3 nodes, 1 Redis | ____/s | ____ ms | ____ ms | |
| Through Express SDK | ____/s | ____ ms | ____ ms | |
| SDK with local reservation | ____/s | ____ ms | ____ ms | Accuracy loss: ____ % |
| Redis memory per 1M keys (per algorithm) | | | | ____ MB |
