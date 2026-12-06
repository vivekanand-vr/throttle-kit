# CI workflow (parked)

`ci.yml` is the GitHub Actions workflow for this repo: path-filtered `java`, `node` and `contracts` jobs
(see [PRODUCT.md §8.5](../PRODUCT.md#85-ci-github-actions)). It lives here, not under `.github/workflows/`,
so GitHub doesn't run it yet.

Pushing files under `.github/workflows/` needs a token with the **`workflow`** scope (classic PAT) or
**Workflows: read and write** (fine-grained PAT). To enable CI:

```bash
mkdir -p .github/workflows
git mv docs/ci/ci.yml .github/workflows/ci.yml
git commit -m "ci: enable GitHub Actions workflow"
git push
```
