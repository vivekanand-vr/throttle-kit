-- GET /v1/audit?ruleId=<name> filters on the rule NAME stored in the diff (so history stays queryable after a
-- rule is deleted), which the (rule_id, at) index of V1 can't serve: every lookup scanned the whole table.
-- An expression index on exactly that expression, ordered like the query's ORDER BY (issue 006).
CREATE INDEX idx_rule_audit_rule_name_at ON rule_audit ((diff ->> 'rule'), at DESC, id DESC);
