# Deleting and re-creating a rule reuses the old rule's counters

**Type:** Bug · **Severity:** Low · **Area:** `rules/RuleService.java#delete`, Redis keys
**Labels:** `bug`

## What's wrong

Redis keys are `rl:{<ruleName>:<identity>}:<algo>`. Deleting a rule leaves its counters in Redis until
their TTL runs out (up to 2 × window, which can be days for long windows). Re-creating a rule with the
**same name and algorithm** picks those counters up, so identities that were throttled under the old rule
start out throttled under the new one.

## Suggested fix (pick one)

- Put the rule's immutable `id` (UUID) in the key instead of the name: `rl:{<ruleUuid>:<identity>}:<algo>`.
  A re-created rule gets a new UUID, so it starts with fresh counters. Note this changes the key format
  in docs §10.3.
- Or include a per-rule "generation" that increases on delete/re-create.

## Done when

- Delete → re-create with the same name → the first check for a previously blocked identity is allowed.
