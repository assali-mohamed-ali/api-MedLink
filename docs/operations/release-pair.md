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

## Partial rollout and rollback

The API and Dashboard staging workflows can roll out independently. A partial rollout
requires an operator to freeze new runs and record both actual running digests before
recovery. For a rollback, verify the previous matched pair and check that it can read
the current Flyway schema and work with the current realm contract. Reapply each
component using its prior digest and corresponding private configuration. Read both
images back, verify health, and rerun authenticated staging acceptance. Keep separate
records of the failed rollout and its recovery.

The deployment workflows target staging. Fully automated cross-host locking, recovery
and paired rollback remain open. The signed acceptance report and live verification
require the authorized staging and release operators.
