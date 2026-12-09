# Unknown ruleIds can fill the rule cache

**Type:** Robustness / security · **Severity:** Low · **Area:** `rules/RuleCache.java`
**Labels:** `security`, `performance`

## What's wrong

`RuleCache` caches "not found" for unknown rule names, so bogus ruleIds don't hit Postgres on every
check. But each *distinct* bogus name is still one Postgres query and one cache entry (max 10,000). A
`CHECK` key that sends random ruleIds causes a steady stream of Postgres lookups and churns the cache.

Caffeine's admission policy (W-TinyLFU) protects frequently used rules from eviction, so real rules are
unlikely to be pushed out. The main cost is the Postgres load.

## Suggested fix (pick one)

- Keep the set of existing rule names in memory (refreshed on `rules.updated` plus every 60 s). Answer
  `404` straight from it without touching Postgres or the per-rule cache.
- Or rate-limit `rule_not_found` responses per service key, using ThrottleKit itself.

## Done when

- 10,000 checks with distinct unknown ruleIds cause at most a bounded number of Postgres queries,
  shown by a test or by counting with a datasource proxy.
