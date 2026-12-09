# Key revocation is announced before the transaction commits

**Type:** Bug · **Severity:** Medium · **Area:** `auth/ServiceKeyService.java#revoke`
**Labels:** `bug`, `security`, `consistency`

## What's wrong

`ServiceKeyService.revoke()` is `@Transactional`. Inside the transaction it:

1. marks the key revoked (`UPDATE api_credential ... RETURNING key_hash`),
2. evicts the key from this node's cache,
3. publishes `keys.revoked` to every node,

and only then commits. Between steps 2–3 and the commit, any node that sees a request with that key
reloads it from Postgres, where it's **not revoked yet** (the change isn't committed), and caches it as
valid for up to `auth.cache-ttl` (60 s).

Rule changes don't have this bug: `RuleService` publishes from a `@TransactionalEventListener` that runs
after commit. Revocation should do the same.

## Why it matters

A revoked key, revoked because it leaked for example, can keep working on some nodes for up to a minute,
although the API reported it revoked.

## Suggested fix

Publish a `KeyRevokedEvent(hash)` inside the transaction and handle it with
`@TransactionalEventListener` (after commit): evict locally, then publish `keys.revoked`. That's the same
pattern as `RuleChangeBroadcaster`.

## Done when

- Eviction and publishing happen only after commit.
- A test shows that a request arriving between revocation and commit can't re-cache the key as valid,
  for example with a `TransactionSynchronization` hook that sends a request before commit.
