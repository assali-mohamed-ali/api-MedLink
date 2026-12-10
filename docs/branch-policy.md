# Branch and release policy

Create development branches from current `master`. Develop on `feat/`, `fix/`,
`core/`, `docs/`, `chore/` or shared `epic/` branches. Submit ordinary PRs, including
Dependabot updates, to `master`. Preserve code-owner reviews and required checks.

Promote reviewed changes through same-repository PRs from `master` to `staging` and
from `staging` to `prod`. Deploy to production only after release-specific acceptance
and approval. Keep the production deployment hold in place until those requirements
are satisfied. The legacy release automation must stay disabled until a separately
reviewed, narrowly authenticated exception exists.

The `branch-policy` workflow uses trusted pull request metadata. It uses no checkout,
secrets or write permissions. A repository administrator must add the check to the
existing rules for each protected target after the workflow reaches that target and
has reported a check. Keep existing requirements. Validate the rules using an allowed
promotion PR and a disallowed development PR without merging either.

The metadata check evaluates branch names and repository identity. Enable strict
required status checks on `master` so development heads must integrate its current
tip and pass CI before merging. Keep that setting in the protected-branch ruleset.
