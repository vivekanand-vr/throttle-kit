# Docker images have never been built or run

**Type:** Chore / risk · **Severity:** Medium · **Area:** `apps/*/Dockerfile`, `deploy/docker-compose.apps.yml`
**Labels:** `chore`, `docker`

## What's wrong

The three Dockerfiles and `pnpm stack:up` were written in Phase 0 but never built. Likely trouble spots:

- `apps/limiter-service/Dockerfile`: `dependency:go-offline ... || true` hides failures; check that the
  Maven wrapper downloads Maven inside the image.
- `apps/aggregator/Dockerfile`: `pnpm deploy --prod --legacy` behaviour on pnpm 11.
- `apps/dashboard/Dockerfile`: Next.js standalone output paths in a monorepo
  (`outputFileTracingRoot`), and whether `.next/static` and `public` are copied to the right place.
- The `limiter` service needs `TK_BOOTSTRAP_ADMIN_KEY` to be at least 16 characters (it is in compose).

## Done when

- `pnpm stack:up` builds all three images and the stack starts.
- `curl -H "Authorization: Bearer tk_dev_admin_change_me" localhost:8080/v1/rules` returns `[]`.
- The dashboard at `localhost:3000/api/health` reports limiter and aggregator as `ok`.
- Optionally, a CI job that builds the images (see issue 015).
