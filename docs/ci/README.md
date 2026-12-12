# CI workflow (written, not yet enabled)

`ci.yml` in this folder is the GitHub Actions workflow for the repository: path-filtered `java`, `node`, `contracts` and `docker` jobs (see [PRODUCT.md §8.5](../PRODUCT.md#85-ci-github-actions)). A pull request that only touches the dashboard doesn't run the Java tests.

It lives here, not under `.github/workflows/`, so GitHub does not run it yet.

## Enabling it

GitHub refuses a push that adds or changes files under `.github/workflows/` unless the token has the **`workflow`** scope (classic personal access token) or **Workflows: read and write** (fine-grained). With an ordinary `repo` token the push fails with "refusing to allow a Personal Access Token to create or update workflow". Create the right token once, then:

```bash
mkdir -p .github/workflows
git mv docs/ci/ci.yml .github/workflows/ci.yml
git commit -m "ci: enable GitHub Actions workflow"
git push
```

After the first green run, add a branch protection rule on `main` that requires the `java` and `node` jobs.
