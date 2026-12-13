# December 9 MedLink remediation register

## Consolidated integration

[API #209](https://github.com/assali-mohamed-ali/api-MedLink/pull/209) and
[Dashboard #69](https://github.com/assali-mohamed-ali/medlink-dashboard/pull/69)
carry the remediation branches. Git ancestry includes the current heads of API
#168 and #202–#208 and Dashboard #68. The results in the original register below
refer to the stated historical commits. In
[API CI run 49116788942](https://github.com/assali-mohamed-ali/api-MedLink/actions/runs/49116788942)
the build job passed. The paired browser job stopped before tests when Maven
Central returned HTTP 429 resolving the Spring Boot Maven plugin.

The integration adds [patient provisioning and account email recovery](patient-provisioning.md),
a [staging release-pair verifier](release-pair.md) and a
[production bootstrap procedure](production-bootstrap.md). Full browser role and
story coverage, live staging evidence and cross-host deployment recovery remain
release requirements. Human AI validation is pending.

## Historical release decision

Production readiness is **BLOCKED**. GitHub's production environment in each repository currently uses custom deployment ref policies with zero allowed branches or tags. Both repositories also have `AUTO_DEPLOY_PROD=false`, changed from `true`. The API already had `ENABLE_AUTO_PROMOTION=false`. Before the hold, both production environments reported unrestricted refs and no environment protection rules. The hold covers the dashboard's legacy production branch and tag path, which its `AUTO_DEPLOY_PROD` variable alone does not cover. Production registration is closed.

The initial investigation used isolated staging checkouts. Review corrections use isolated master-based candidates or the existing master-targeted PRs. Both existing worktrees, local branches and stashes were preserved. The audit findings referenced in the request were used as the intake register.

## Findings and disposition

| Finding | Severity | Verified cause and affected files | Remediation, tests and evidence | Issue and PR | Status |
| --- | --- | --- | --- | --- | --- |
| AUTH-01 | High | Production intentionally disables signup in `deploy/env/production.env` and `application-prod.yml`. The signup page previously displayed the same consent fetch failure for deliberate closure and an outage. | Public consent returned 200 in staging and 503 in production. Dashboard distinguishes closure on both policy fetch and registration submit. Component coverage passes. Existing `ConsentFunctionalTest.java` covers missing, blank, stale and persisted consent. Live valid registration, delivery and legal approval are pending. | [Dashboard #64](https://github.com/assali-mohamed-ali/medlink-dashboard/issues/64) · [Dashboard PR #65](https://github.com/assali-mohamed-ali/medlink-dashboard/pull/65) | LOCAL_VERIFIED |
| AUTH-02 | Critical | Original valid-account failure remains unconfirmed. Anonymous access and CSRF bootstrap responded at both edges. No approved three-role staging credential set or controlled inbox was available for a live reproduction. | Isolated Keycloak functional checks exercised patient login, lockout, email verification, staff and practitioner MFA, session rotation and refusals. The deployed three-role flow, activation, reset, expiration and revocation still need live evidence. | [API #179](https://github.com/assali-mohamed-ali/api-MedLink/issues/179) · [API PR #190](https://github.com/assali-mohamed-ali/api-MedLink/pull/190) | BLOCKED |
| AUTH-03 | High | `LoginService.java` previously rejected multiple recognized roles but permitted a token with zero recognized roles to reach provisioning. | Missing recognized roles are refused before provisioning. Existing role matching excludes Keycloak built-ins. The isolated login and console-staff functional suites passed all 14 tests, including provider session cleanup, valid roles and conflicting roles. Staging rollout pending. | [API #188](https://github.com/assali-mohamed-ali/api-MedLink/issues/188) · [API PR #190](https://github.com/assali-mohamed-ali/api-MedLink/pull/190) | CI_VERIFIED |
| AUTH-04 | High | `keycloak/realm-medlink.json` defines the BFF realm role mapper. Deployed realm, groups, administrators, mapper configuration and permissions require authorized private readback. | Added an offline dry-run checker for private partial exports. A private partial export from isolated Keycloak 26.8.1 matched the contract. Reports contain only baseline field names. Live readback, service-account permission inspection, controlled apply and rollback are pending. | [API #196](https://github.com/assali-mohamed-ali/api-MedLink/issues/196) · [API PR #200](https://github.com/assali-mohamed-ali/api-MedLink/pull/200) · [API #68](https://github.com/assali-mohamed-ali/api-MedLink/issues/68) | LOCAL_VERIFIED |
| AUTH-05 | High | `apiClient.ts` ignored the CSRF bootstrap result and could send writes without a CSRF cookie. `JsonAccessDeniedHandler.java` did not distinguish Spring's CSRF rejection from authorization failures. | Bootstrap requires HTTP 204 and a readable token. Only explicit HTTP 403 `CSRF_REJECTED` allows a single replay. HTML success responses become typed errors. Focused React/Vitest and real-API tests passed. Live rollout and stale-token browser acceptance pending. | [Dashboard PR #65](https://github.com/assali-mohamed-ali/medlink-dashboard/pull/65) · [API PR #190](https://github.com/assali-mohamed-ali/api-MedLink/pull/190) | LOCAL_VERIFIED |
| MAIL-01 | High | `deploy/render-env.py` treated `MAIL_PASSWORD` as optional. The fallback environment could likewise start without SMTP credentials. | Vault renderer and server Compose configuration now require SMTP credentials. Staging and production Spring profiles verify the SMTP TLS peer name. Docker-backed config tests passed. SMTP connection and controlled inbox delivery require operator validation. | [API #189](https://github.com/assali-mohamed-ali/api-MedLink/issues/189) · [API PR #191](https://github.com/assali-mohamed-ali/api-MedLink/pull/191) | LOCAL_VERIFIED |
| MAIL-02 | High | The public registration flow calls SMTP after persisting the token. Durable appointment notification patterns cover only selected workflows. See `RegistrationService.java`, `EmailVerificationService.java`, and `MailService.java`. | Account mail now uses a transactional outbox with encrypted payloads, a bounded background worker, retry backoff, terminal failure, payload discard and seven-day retention. Pending/oldest-age and outcome metrics exist. Functional tests cover a two-connection pool with a slow relay and terminal relay failure without retained payload. Controlled staging delivery and alert routing remain operator evidence. | [API #197](https://github.com/assali-mohamed-ali/api-MedLink/issues/197) · [API #183](https://github.com/assali-mohamed-ali/api-MedLink/issues/183) · [API #184](https://github.com/assali-mohamed-ali/api-MedLink/issues/184) | LOCAL_VERIFIED |
| IDENTITY-01 | High | `RegistrationService.java` compensates after partial persistence by calling Keycloak delete. A failure of that call only logs a warning. | Durable operation and evidence-driven reconciliation remain open. Operator review is required before any existing identity is removed. | [API #192](https://github.com/assali-mohamed-ali/api-MedLink/issues/192) | OPEN |
| ENV-01 | High | No validated staging fixture deployment is available in the inspected Compose flow. | Dedicated synthetic fixtures, matched identity UUIDs, Vault, controlled mail, clinical data and checks are outstanding. Existing development seeds are unsuitable for staging. | [API #198](https://github.com/assali-mohamed-ali/api-MedLink/issues/198) | OPEN |
| ENV-02 | High | Production initialization has no validated initial-staff bootstrap with approved identities in the current evidence. | Approved recipients, audited invitations, activation, MFA and idempotence remain pending. No production account was created. | [API #199](https://github.com/assali-mohamed-ali/api-MedLink/issues/199) | BLOCKED |
| ENV-03 | High | Existing edge smoke checks prove availability, while the deploy action verifies its own immutable digest. There is no verified composite check for identity, reference data and paired releases. | Database, private realm, identity and environment policy checks still need to be wired to acceptance. | [API #193](https://github.com/assali-mohamed-ali/api-MedLink/issues/193) | OPEN |
| OPS-01 | Critical | Referenced dashboard run skipped both production jobs despite successful staging jobs. A staging push necessarily skips its legacy prod/tag job. The direct prod job has a separate historical variable gate in `.github/workflows/container-security.yml`. Its historical variable value is unavailable. | Both GitHub production environments and the direct auto-deploy variables were placed on hold. Historical skip cause for the direct job remains unconfirmed. | [API #193](https://github.com/assali-mohamed-ali/api-MedLink/issues/193) | OPEN |
| OPS-02 | Critical | Each `wait-for-staging.sh` invocation looks for successful jobs in the other repository. The shown workflow checks lack a shared immutable release identifier. | Added a signed manifest/evidence verifier and a shared-lock coordinator that deploys API then Dashboard, requires digest readback and rolls back attempted components in reverse order. Offline tests cover success, partial failure, wrong readback, failed rollback and lease contention. Shared lock/state storage and a live staging readback remain operator evidence. | [API #193](https://github.com/assali-mohamed-ali/api-MedLink/issues/193) | LOCAL_VERIFIED |
| OPS-03 | High | The API staging branch contains master. Dashboard master-only commits translate the README. Dashboard staging-only commits are promotion merges and an attestation fix. Dashboard prod currently contains staging. | See branch baseline. Commit review and branch reconciliation remain open. | [API #193](https://github.com/assali-mohamed-ali/api-MedLink/issues/193) | OPEN |
| OPS-04 | Medium | Workflow logs identify deployment inputs and the API job verifies its own digest. Public responses did not establish running image digests. | Safe public version reporting and pair readback remain open. Host inspection needs approved access. | [API #193](https://github.com/assali-mohamed-ali/api-MedLink/issues/193) | OPEN |
| E2E | Critical | Existing dashboard browser smoke uses loopback API fixtures. The referenced staging workflows checked health and basic routes. | Live browser smoke passed six public staging checks and four read-only production checks. The dashboard promotion path now waits for the new smoke after staging jobs. Authenticated acceptance requires synthetic identities, controlled mail, and deployable paired images. | [API #179](https://github.com/assali-mohamed-ali/api-MedLink/issues/179) · [Dashboard PR #66](https://github.com/assali-mohamed-ali/medlink-dashboard/pull/66) | BLOCKED |
| SEC | High | Threat model and existing issues identify core hardening areas. Live Keycloak admin MFA, role permissions, runtime headers and object controls require targeted evidence. | Auth role guard and SMTP TLS hostname changes are included in the first batches. Complete access matrix, private infrastructure checks and DevSecOps gates remain pending. | [API #57](https://github.com/assali-mohamed-ali/api-MedLink/issues/57) · [API #64](https://github.com/assali-mohamed-ali/api-MedLink/issues/64) · [API #68](https://github.com/assali-mohamed-ali/api-MedLink/issues/68) | OPEN |
| MON | High | Existing Prometheus and Alertmanager configuration require delivery and coverage verification. | Added login error and latency alerts, SMTP result metrics and alerts, and a stricter API 5xx threshold. Unit test and promtool pass. Live scraping, outbox and identity metrics, dependency alerts and routing remain pending. | [API #163](https://github.com/assali-mohamed-ali/api-MedLink/issues/163) · [API PR #194](https://github.com/assali-mohamed-ali/api-MedLink/pull/194) | LOCAL_VERIFIED |
| RESTORE | High | The repository records a historical developer recovery drill and an open production off-host recovery gap. | A fresh isolated drill restored both encrypted PostgreSQL backups, confirmed the same synthetic identity UUID in both databases, and verified Keycloak realm discovery after restart. Off-host production backups and encrypted document recovery remain blocked on access. See [backup and restoration](backup-restore.md). | [API #182](https://github.com/assali-mohamed-ali/api-MedLink/issues/182) | BLOCKED |

## Branch and deployment baseline

| Repository | `master` | `staging` | `prod` | `master...staging` | `staging...prod` |
| --- | --- | --- | --- | --- | --- |
| API | `03fa6d8` | `a596884` | `5207cad` | 0 / 50 | 1 / 0 |
| Dashboard | `1cd7745` | `a4c77c8` | `78b1b84` | 2 / 5 | 0 / 2 |

The counts are from `git rev-list --left-right --count`. The historical drafts were based on staging. The code owner requires development branches from current master, ordinary PRs into master, and reviewed master → staging → prod promotion. The staging-based drafts remain on hold pending reconciliation. CI and local test results below provide evidence for the tested commits. They do not establish a deployment or live fix.

- API staging and production jobs for run 46114982100 logged `sha256:6951a1eba199f40af5afc17021cef454430b1b55b7e86acac733f731e1d5cf97`. [API CD run](https://github.com/assali-mohamed-ali/api-MedLink/actions/runs/46114982100)
- Dashboard staging run 46108921373 logged `sha256:3593970705eabae247c17187057e09b2c918f19c6d9dfb2ad2c98ed2764b54ba`. Both production jobs were skipped. Dashboard run 46108921368 passed lint, type-check and build. [Dashboard CD run](https://github.com/assali-mohamed-ali/medlink-dashboard/actions/runs/46108921373) · [Dashboard CI run](https://github.com/assali-mohamed-ali/medlink-dashboard/actions/runs/46108921368)
- These are historical deployment digests. The production dashboard digest and current running digests require private host inspection. Strict SSH with documented fingerprints reached all three deployment hosts, which refused the available key with `Permission denied (publickey)`.

## Verification and deployment procedure

- Use the live authentication suite with operator-approved synthetic staging identities, a controlled mailbox and a disposable clinical fixture set. Production smoke may read public routes and authentication state anonymously. It must not create accounts, send mail, or create records.
- Before merging, verify protected-branch requirements and require CodeQL, dependency/secret/container scans, DAST, SBOM, signature and provenance checks. The reported historical attest jobs succeeded. Independent artifact-signature and provenance verification for the remediation image pair is outstanding.
- Deploy the reviewed API change to staging first so the dashboard can recognize the explicit CSRF refusal. Older APIs remain compatible with the dashboard's ordinary 403 handling. Deploy and validate the dashboard on the same release candidate.
- Before deploying the SMTP change, confirm the expected sender and secret exist in the approved Vault paths `medlink/staging/api` and `medlink/prod/api`. Use the stdin-based secret procedure in [Vault operations](vault.md). An authorized operator can verify presence without showing the secret with `vault kv get -format=json medlink/staging/api | jq -e ' .data.data.MAIL_PASSWORD | strings | length > 0 ' >/dev/null` (repeat with `medlink/prod/api`). On the host, use `docker compose --env-file .env -f docker-compose.yml -f docker-compose.server.yml config -q` to verify without printing rendered credentials. Confirm actual SMTP delivery through a controlled recipient. Never use a real patient's address.
- From an authorized deployment host, obtain service IDs with `docker compose ps -q <service>` in the relevant Compose project. Use `docker inspect --format '{{.Config.Image}}' <container-id>` for the precise requested ref. Compare with the release record and confirm image RepoDigests with `docker image inspect --format '{{json .RepoDigests}}' <image>`. Record both components and both environments in the deployment log.
- If staging is degraded after deployment, choose an independently verified compatible prior pair from deployment records, verify both attestations, inspect migration compatibility, and have the authorized operator redeploy both components by immutable digest as described below. Verify the actual digests, the anonymous smoke, and authenticated synthetic checks before closing the incident. Production rollback requires separate approval and a production ref admitted for that rollback. See [server operations](servers.md) and [backup and restore](backup-restore.md).

### Approved operator rollback

Use verified prior image references from the same compatible release. Confirm the rollback can read the current schema
and that no deployment is running. Record the currently deployed pair first. Back up each environment file to a
private, operator-controlled location before updating its image line.

From the API deployment directory, set the approved `APP_IMAGE` in `.env` using the existing image-update script
when available or the procedure in [deployment rollback](../DEPLOYMENT.md#rollback). Apply the server overlay:

```sh
docker compose --env-file .env -f docker-compose.yml -f docker-compose.server.yml config -q
docker compose --env-file .env -f docker-compose.yml -f docker-compose.server.yml pull app
docker compose --env-file .env -f docker-compose.yml -f docker-compose.server.yml up -d --no-build app
```

From the dashboard deployment directory, set the approved `FRONTEND_IMAGE` digest in `.frontend.env` and retain
`FRONTEND_HOST_PORT`. Recreate only the dashboard service:

```sh
docker compose --env-file .frontend.env -f docker-compose.frontend.yml config -q
docker compose --env-file .frontend.env -f docker-compose.frontend.yml pull dashboard
docker compose --env-file .frontend.env -f docker-compose.frontend.yml up -d --no-build dashboard
```

Verify both running digests, `/readyz`, `/healthz` and the public authentication smoke. Validate authenticated
workflows exclusively in staging. Keep the hold in place if any check fails. If the target pair requires an older
schema, stop and use the approved restore runbook after reviewing write-loss implications.

### Production hold and release resumption

Verify the hold as a GitHub environment administrator. Both results should be zero.

```sh
for repo in api-MedLink medlink-dashboard; do
  gh api "repos/assali-mohamed-ali/$repo/environments/production/deployment-branch-policies" --jq .total_count
  gh variable list --repo "assali-mohamed-ali/$repo" --json name,value --jq '.[] | select(.name=="AUTO_DEPLOY_PROD" or .name=="ENABLE_AUTO_PROMOTION")'
done
```

After approval and a release-specific acceptance pass, use a narrowly scoped production deployment rule for the approved ref and verify the existing CODEOWNERS and branch protections. Keep the two repository automation variables false until a paired-release gate exists and is verified. For emergency reinstatement of the hold, remove the approved deployment ref rule and verify zero rules again. The prior unrestricted policy was `deployment_branch_policy: null`. Restoring it requires a separate explicit production decision. Neither app PR enables production registration. Follow the [product decision and approval procedure](../product-decisions.md) to activate registration after the code owner and legal reviewer approve the exact text and version. Re-close by restoring `APP_CONSENT_AVAILABLE=false` and verifying the public 503 response.

## Submitted batches and verification evidence

| Batch | Commit SHA | Draft PR |
| --- | --- | --- |
| API authentication and CSRF | `649ef1c1cd000f91f76729035847d204fce03b01`, `cfa140080aa232b86575a071e6079e55e577c112` | [API #190](https://github.com/assali-mohamed-ali/api-MedLink/pull/190) |
| Dashboard authentication and consent | `00b5dd0e57c830c806cda44a1644f3dc3a87194e` | [Dashboard #65](https://github.com/assali-mohamed-ali/medlink-dashboard/pull/65) |
| SMTP deployment configuration | `dd196e4429fddf2eeeda0fa75922a093ec4f2f08` | [API #191](https://github.com/assali-mohamed-ali/api-MedLink/pull/191) |
| Live public authentication smoke | `6bd87f768de5f6872a3ae9cc692dcac8e77d34b1` | [Dashboard #66](https://github.com/assali-mohamed-ali/medlink-dashboard/pull/66) |
| Read-only Keycloak realm drift check | `ac98ea207704ea2a0da8126de50b68b60e718455` | [API #200](https://github.com/assali-mohamed-ali/api-MedLink/pull/200) |
| Authentication and SMTP monitoring | `27c62356339703aca4b6d45781b28e9d1aa37e04` | [API #194](https://github.com/assali-mohamed-ali/api-MedLink/pull/194) |

No application PR has been merged. The batches preserve BFF session and token ownership, MFA, RBAC and the dashboard layout and styles. The realm checker is read-only. These batches require no database migrations. The registration page changes the status text and retry behavior inside the existing consent section.

| Executed command | Evidence |
| --- | --- |
| `git fetch origin master staging prod` in both repositories | Fetched deployment branches and recorded exact heads above. |
| `./mvnw -o -B -Dtest=LoginFunctionalTest,ConsoleStaffAccountFunctionalTest verify` | 14 authentication tests passed with isolated Keycloak, PostgreSQL and Mailpit. |
| `./mvnw -B clean verify` | Initial baseline run overlapped a compile in the same checkout and generated class-loading failures. Discard the result as a baseline. A clean run on the auth branch subsequently reached 1,306 tests with one stale CSRF error-code assertion. The assertion was updated to require the new exact code while retaining the status and JSON checks. |
| `./mvnw -o -B clean verify` | 1,303 of 1,306 backend tests passed after the CSRF contract assertion change. Three patient-export cases failed while obtaining staff MFA emails from Mailpit. All six ownership tests passed in this run. |
| `./mvnw -o -B -Dtest=LoginFunctionalTest,ConsoleStaffAccountFunctionalTest,OwnershipFunctionalTest,PatientExportFunctionalTest verify` | All 23 passed on retry, including all three patient-export cases that failed while obtaining MFA mail in the full local run. |
| `python3 -B -m unittest discover -s keycloak -p 'test_*.py'` | All three tests passed. A disposable Keycloak 26.8.1 partial export also returned `consistent` with zero reported fields. |
| GitHub CI `./mvnw -B --no-transfer-progress --fail-fast clean verify` and `./mvnw -B --no-transfer-progress --fail-fast test -Dsurefire.runOrder=reversealphabetical` | Both runs passed all 1,306 tests on the API auth PR head. The repository pre-commit step passed. [API CI evidence](https://github.com/assali-mohamed-ali/api-MedLink/actions/runs/48353319522/job/148479557486) |
| `npm ci` | Lockfile installation succeeded. npm reported one low-severity advisory. |
| `npm test -- --maxWorkers=2 src/shared/api/apiClient.test.ts src/features/auth/pages/SignupPage.test.tsx src/app/sessionExpiry.test.tsx` | 36 of 36 passed. |
| `npm test -- --maxWorkers=2` | Full local attempt on the dashboard auth commit passed 654 of 664. Route and component timeouts remain under investigation. Four affected test files ran separately on unchanged staging source with one worker and passed all 44 tests. |
| `npm test -- --maxWorkers=1` | Final serial dashboard run passed all 664 tests across 91 files. |
| `npm run lint` and `npm run build` | Passed with five lint warnings in existing files. This repository uses Oxlint and TypeScript with Vite. |
| `npm run check:contrast`, `npm run check:budget` | 49 contrast pairs passed. First-load JavaScript was 107.4 kB gzip against 110 kB, fonts were 48.4 kB against 90 kB. |
| `python3 scripts/ci/browser-smoke.py` | Passed eight loopback browser scenarios. This script uses API fixtures. |
| `python3 scripts/ci/live-auth-smoke.py staging --report /tmp/medlink-staging-smoke.json` | Six checks passed. Browser loaded signup, observed required current consent, checked the Secure and SameSite cookie, observed CSRF enforcement and synthetic invalid-credential rejection, and verified no session opened. |
| `python3 scripts/ci/live-auth-smoke.py production --report /tmp/medlink-production-smoke.json` | Four read-only checks passed. Signup loaded, consent was explicitly closed, the secure CSRF cookie was present, and no authenticated session existed. |
| `bash deploy/test/render-env.test.sh`, `bash scripts/ci/check-deploy-config.test.sh` | Both passed, including rejection of missing SMTP credentials from Vault and fallback Compose settings. |
| `docker run --rm -i rhysd/actionlint:1.7.12 - < .github/workflows/container-security.yml` | Passed on the dashboard smoke workflow. |
| `./mvnw -o -B -Dtest=MailMetricsTest test` | SMTP success and failure counters passed. |
| `docker run --rm --entrypoint /bin/promtool -v "$PWD/monitoring/alerts:/alerts:ro" prom/prometheus:v3.15.0 check rules /alerts/alert-rules.yml` | All nine Prometheus rules validated. |
| `bash /tmp/medlink-remediation-restore.sh` | Local Compose drill passed using PostgreSQL 16 and Keycloak 26.8.1 with a synthetic realm. Same-run encrypted backups recovered the application marker, matching Keycloak identity UUID and realm discovery. |
| `bash scripts/db-backup.test.sh`, `bash .github/scripts/test/wait-for-staging.test.sh`, `bash .github/scripts/test/cd-attestations.test.sh` | Backup guardrails passed all 17 script cases, staging wait passed, and attestation workflow configuration checks passed. |

Playwright ran with the existing pinned 1.57.0 package and Ubuntu 24.04 Chromium build in temporary storage, since the local Ubuntu 26.04 host is outside that package's supported matrix. The proposed CI job explicitly uses Ubuntu 24.04.

GitHub ran frontend CI, CodeQL, secrets and container security for dashboard PRs #65 and #66 and those runs passed. At the time of verification, API SMTP PR #191 reported passing CodeQL, SCA, DAST, secrets and container checks. API PR title formatting was corrected after the initial title check. The repository's AI contribution disclosure check requires the code owner's human review box. Every draft discloses AI usage and leaves that confirmation unchecked. API PRs #190, #191 and #194 subsequently passed GitHub CI, CD, CodeQL, SCA, DAST, container and secret checks. The monitoring CD job passed after retrying a Maven Central resolution failure. Verify all checks on the exact head commit before approving.

## Outstanding approvals and access

- Have the staging operator provision a controlled mailbox and one synthetic account from each application role, then make test access available through staging-scoped Vault. Run authenticated staging acceptance and record the exact pair and result before production review.
- Have the infrastructure owner provide read-only access to the current Compose digests, private Keycloak configuration and operational metrics. Supply a separately authorized Alertmanager destination. Verify mail authentication and controlled delivery before accepting the SMTP batch.
- Use distinct, approved initial production staff identities for production bootstrap. Production registration still needs the documented code-owner and legal approval.
- Keep the production hold until code-owner review, complete paired staging acceptance, security checks, and a coordinated rollback plan are recorded.
