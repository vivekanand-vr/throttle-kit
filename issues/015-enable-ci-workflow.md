# Enable the CI workflow

**Type:** Chore · **Severity:** Medium · **Area:** `docs/ci/ci.yml` → `.github/workflows/ci.yml`
**Labels:** `chore`, `ci`

## What's wrong

The GitHub Actions workflow (path-filtered `java`, `node` and `contracts` jobs) is parked in `docs/ci/`,
because the personal access token used for pushing lacked the `workflow` scope. Until it's enabled,
nothing checks pull requests automatically. That includes the Testcontainers suites and the "generated
contract types are committed" check.

## Status

The parked workflow (`docs/ci/ci.yml`) now also has a `docker` job that builds the three images, which was the optional
extra in this issue (the images build and run, verified in Phase 8). What is left needs your GitHub account: a token
with the `workflow` scope, then moving the file.

## Steps

1. Create a token with the `workflow` scope (classic) or "Workflows: read and write" (fine-grained).
2. `git mv docs/ci/ci.yml .github/workflows/ci.yml`, commit and push (see `docs/ci/README.md`).
3. Add branch protection on `main` requiring the `java` and `node` jobs.

## Done when

- A pull request shows the three jobs running and green.
- The `docker` job is green too.
