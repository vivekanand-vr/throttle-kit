# The dashboard login has no limit on guesses

**Type:** Security · **Severity:** Medium · **Area:** `apps/dashboard` (`app/login/actions.ts`)
**Labels:** `security`, `dashboard`

## What's wrong

A wrong password waits 500 ms before answering, but nothing limits how many attempts run **in parallel**.
A script that sends 100 attempts at once still tests 100 passwords every 500 ms. Found in the Phase 8
security review (docs/PRODUCT.md §15).

The dashboard holds the ADMIN key, so its password protects every rule and service key.

## Suggested fix

Use ThrottleKit itself: a `dashboard-login` rule (e.g. `SLIDING_WINDOW`, 5 per 15 minutes,
`FAIL_CLOSED`), checked in the login action with the client IP and also with a global identity, so
spreading guesses over many IPs doesn't help either. A real deployment would put this behind a proxy
that sets `X-Forwarded-For`; only trust that header when it comes from that proxy.

Simpler fallback: an in-process counter of failed attempts per minute (one dashboard instance).

## Done when

- A test shows the 6th wrong attempt within the window is refused without checking the password.
- Correct logins still work after the window has passed.
