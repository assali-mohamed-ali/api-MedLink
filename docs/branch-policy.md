# Branch and release policy

Create development branches from current `master`. Develop on `feat/`, `fix/`,
`core/`, `docs/`, `chore/` or shared `epic/` branches. Submit ordinary PRs, including
Dependabot updates, to `master`. Preserve code-owner reviews and required checks.

Promote reviewed changes through same-repository PRs from `master` to `staging` and
from `staging` to `prod`. Deploy to production only after release-specific acceptance
and approval. Keep the production deployment hold in place until those requirements
are satisfied. The legacy release automation must stay disabled until a separately
reviewed, narrowly authenticated exception exists.

The `branch-policy` workflow runs trusted target-branch code and uses read-only repository
contents access. It checks branch names, same-repository promotion identity, and whether
a development PR's head contains the current `master` commit. A failed GitHub API lookup
blocks the check. Keep strict required status checks enabled on `master` to handle a
branch advance after the workflow finishes.

The repository administrator should validate check attribution on each target once the
workflow reaches it. Use an allowed promotion PR and a disallowed development PR for
`staging` and `prod`. On `master`, test both a development head containing the current
tip and a stale one. Require the `branch-policy` check from GitHub Actions only after
those cases report on the expected PR commits. Keep existing review and check requirements.
