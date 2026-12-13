# Staging release pair

A candidate is identified by both source commits, both immutable GHCR references,
the successful Flyway version and the SHA-256 of the reviewed Keycloak contract.
GitHub Actions performs staging smoke for each component. The source-pair CI job
builds the pinned Dashboard commit and exercises the API locally with disposable
dependencies. Each supplies its own evidence with its run and commit.

Capture the running image on each staging host. Run
`bash deploy/release/read-running-image.sh CONTAINER_ID` with the ID returned by
the staging Compose project. The script reports the digest reference only after
comparing the container's actual image ID with the local image for that reference.
Record Flyway's latest successful version using a read-only database connection.
Record the hash of the identity contract and the result of the private checks in
[Keycloak realm operations](keycloak-realm.md). Keep the private readbacks in the
restricted evidence store.

After real-browser staging acceptance completes, record the digest and source pairs
and the exact report hash in a release manifest. The release owner reviews the
report and signs the manifest bytes using the approved release-signing key.
Use JSON for the acceptance report, including `environment` set to `staging`,
`runner`, `outcome`, both measured component objects, the measured migration and
realm contract fields, and ordered role and story lists identical to those in the
signed record. Retain the report, signed manifest and signature bundle by manifest
SHA-256 in the controlled evidence store. Keep each release's bundle and approval together.

The manifest contains these fields:

| Field | Value |
| --- | --- |
| `schema` and `environment` | Integer `1` and string `staging` |
| `api` and `dashboard` | Objects with full `commit` and digest-pinned `image` |
| `databaseMigration` | Successful Flyway version as a string |
| `identityContractSha256` | Reviewed realm contract hash, as lowercase hexadecimal |
| `acceptance` | `outcome` of `passed`, `runner` of `real-chromium`, lists of `roles` and `stories`, `evidenceSha256`, both measured component objects, and measured migration and identity contract fields |

Verify with the approved public key obtained separately from the release artifacts:

```sh
python3 deploy/release/verify-pair.py release.json --evidence acceptance.json \
  --bundle release.sigstore.json --trusted-key /secure/approved-release.pub
```

The verifier enforces equality of both pairs, schema and realm contract. It verifies
the report hash, authenticates the release record and verifies both image signatures
and GitHub SLSA build provenance against each exact commit, staging ref and workflow.
A trusted signer attests to the truth and completeness of the associated report. A
successful exit prints the release manifest identifier. See the
[GitHub attestation reference](https://cli.github.com/manual/gh_attestation_verify)
and [Cosign signature verification](https://docs.sigstore.dev/cosign/verifying/verify/).

## Coordinated rollout and rollback

`deploy/release/coordinate.py` runs a verified pair as one locked operation. Put its
lock and state files on storage shared by every release runner, so two runners cannot
deploy different pairs at the same time. The operator-owned plan is JSON: each
component has `deploy`, `read` and optional `rollback` argv lists, with `{image}`
substituted inside an argument and no shell evaluation. A `read` command must print
exactly the running immutable image reference, ideally through
`deploy/release/read-running-image.sh`.

```sh
python3 deploy/release/coordinate.py release.json --evidence acceptance.json \
  --bundle release.sigstore.json --trusted-key /secure/approved-release.pub \
  --plan /secure/staging-rollout.json \
  --lock /shared/medlink-release.lock --state /shared/medlink-release-state.json
```

The coordinator acquires the shared lock, re-verifies the signed pair under it, reads
both prior images, deploys the API first and then the Dashboard, and requires an exact
digest readback after each. If either deployment or readback fails, it rolls back the
attempted components in reverse order and reads each previous digest back. Its state
file records `succeeded`, `rolled_back` or `manual_recovery` with prior, target and
running references. A failed rollback is never reported as recovered. Flyway and
Keycloak remain forward-compatible responsibilities: the API migration must run before
the Dashboard release, and a rollback is attempted only when the previous API can read
the current schema and realm contract. Otherwise stop and use the recorded previous
pair under the operator change process. Rerun authenticated staging acceptance after
any recovery.

The deployment workflows still target staging separately; the coordinator is the
documented production-grade gate and is exercised offline in CI. The signed acceptance
report, shared lock/state storage and live readbacks still require the authorized
staging and release operators.
