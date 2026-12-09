# Filtering the audit log by rule can't use an index

**Type:** Performance · **Severity:** Low · **Area:** `rules/RuleAuditRepository.java#find`, Flyway
**Labels:** `performance`, `database`

## What's wrong

`GET /v1/audit?ruleId=<name>` filters with `WHERE diff ->> 'rule' = :rule`. The only index is
`idx_rule_audit_rule_at (rule_id, at DESC)`, which this query doesn't use, so every audit lookup is a
full table scan. That's fine at hundreds of rows and slow at millions.

Filtering by name (not `rule_id`) is deliberate: history stays queryable after a rule is deleted.

## Suggested fix

Flyway `V2`: either add an expression index
`CREATE INDEX idx_rule_audit_rule_name_at ON rule_audit ((diff ->> 'rule'), at DESC);`
or add a real `rule_name` column (backfilled from `diff`) with an index, and query that.

## Done when

- `EXPLAIN` for the audit query shows an index scan.
