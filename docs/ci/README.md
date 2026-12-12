# CI workflow

`.github/workflows/ci.yml` is the GitHub Actions workflow for this repo: path-filtered `java`, `node`, `contracts` and
`docker` jobs (see [PRODUCT.md §8.5](../PRODUCT.md#85-ci-github-actions)). A pull request that only touches the dashboard
doesn't run the Java tests.

## Pushing it needs the right token

GitHub refuses a push that adds or changes files under `.github/workflows/` unless the token has the **`workflow`** scope
(classic personal access token) or **Workflows: read and write** (fine-grained). A push with an ordinary `repo` token
fails with "refusing to allow a Personal Access Token to create or update workflow". Create the token once, then push as
usual.

## Branch protection

After the first green run, add a branch protection rule on `main` that requires the `java` and `node` jobs.
