# Consolidated integration acceptance

PR history was checked against the published heads. [API #209](https://github.com/assali-mohamed-ali/api-MedLink/pull/209) contains the heads of #168 and #202–#208. [Dashboard #69](https://github.com/assali-mohamed-ali/medlink-dashboard/pull/69) contains the head of #68. This table records the main regression contract and subsequent edits observed at the consolidated starting head.

| Prior PR | Included head | Reconciliation |
| --- | --- | --- |
| API #168 | `7a190e8d9d3b505e34bd7a3c56b26abe79774ade` | Staff account results retain batched patient-profile detection. Original patch paths match the consolidated tree. |
| API #202 | `1a895abf2467a04963441df34beaf5133860e793` | Attestation, Vault subject binding and failure handling survive staging-only Vault and deployment changes. Workflow and Vault paths changed after consolidation. |
| API #203 | `ad5ae740e87ffae02d3d0a2a86e89358621138a2` | Ordinary human disclosure remains required. Only the contributing guide changed among original patch paths. |
| API #204 | `31f2a17f8db7cecd9acd4f659a2832fd4c57b157` | Role validation and session-bound write protection remain. The paired checkout pin changed in CI. |
| API #205 | `79aec5a745c4faafcce159ff8803b95832dc2a49` | The original patch paths match apart from CI. The realm apply tool covers allowlisted fields, with exclusive maintenance still required. |
| API #206 | `0c33e7b89e4c221c7ce8531d216ece1fa1ecf782` | Account-operation retries respect due times. Original patch paths match. |
| API #207 | `ed8ba2f0c3268487d8d9f02fb070db11ea2e822f` | Document size limits and durable cleanup remain. Continued checks of abandoned uploads cover a PUT that completes after the first delayed DELETE. |
| API #208 | `763d636501dcd3b9898dbc750724dd1c834d3f6c` | PostgreSQL distinct-patient aggregation remains. Original patch paths match. |
| Dashboard #68 | `8d3d37945817f0a1b87d50941ddc28b56dd3d7ac` | Session-bound writes and CSRF recovery remain exercised by the paired CSRF driver. |

## Final integration remediation

The consolidated branches now address the seven remaining review findings:

| Finding | Correction | Evidence |
| --- | --- | --- |
| Activation rollback | `deploy/install-compose-config.sh` keeps the host lock through rollout and readiness, records the previous digest-pinned image, and restores it after a failed rollout or readback. The snapshot is retained with the failure reason. | `deploy/test/install-compose-config.test.sh` (success, readiness failure with rollback, failed rollback). |
| Email outbox | Account mail is queued in the token transaction and delivered by a bounded background worker with encrypted payloads, retry backoff, terminal failure, payload discard and retention. Pending age and outcome metrics are exposed. | `VerificationOutboxFunctionalTest` (pool of two with a slow relay, terminal failure without payload) and the provisioning runbook. |
| Abandoned uploads | Recovery deletes immediately when possible, then keeps a tombstone checked daily for seven days. The final check deletes once more and removes the row, so the ledger is bounded. Late PUTs are still covered. | `PatientDocumentFailureIntegrationTest` with real MinIO, including late PUT and the retention bound. |
| Realm maintenance | Apply and rollback require an exclusive lease. The tool still refuses a plan whose approved fields changed, leaves other managed fields alone, and documents that Keycloak has no atomic conditional update. | 15 Keycloak tests, including lease contention and a concurrent unrelated change. |
| Release pair and recovery | `deploy/release/coordinate.py` re-verifies the signed pair under a shared lock, deploys API before Dashboard, requires exact digest readback, and rolls back attempted components in reverse order with a recorded `succeeded`, `rolled_back` or `manual_recovery` state. | 7 coordinator tests plus the existing stale-pair and provenance tests; CI runs both suites. |
| Dashboard compatibility | The API publishes `X-MedLink-Write-Context-Contract: 1`. The client bootstraps the session-generation cookie before a write and refuses a successful answer without the matching contract. | API `LoginFunctionalTest` and dashboard `apiClient.test.ts` (capture, bootstrap, missing and wrong version). |
| Production path | The dashboard staging workflow has no production deploy job and the configuration guard rejects a production path. Production deployment variables remain on hold. | `scripts/ci/check-deploy-config.test.sh` and the dashboard workflow review. |

The shared lock/state location, signed pair, live readbacks and deployed staging
acceptance are operator-supplied. The coordinator is offline-tested; no live
rollout is implied.

## Browser scope on disposable dependencies

The browser job builds the pinned Dashboard and tests against disposable PostgreSQL,
Keycloak and Mailpit. The protected-route checks are deliberately narrower than story
acceptance. Full browser acceptance for all stories against deployed staging digests
is pending. The existing [backlog coverage matrix](../backlog-coverage.md) identifies
backend and component tests for each story.

| Story | Actor | Workflow | Consolidated Chromium scope |
| --- | --- | --- | --- |
| US-01 | Patient | Création de compte patient | Registration and Mailpit verification |
| US-02 | Patient | Connexion patient | Sign-in, refresh, protected route, role denial and logout |
| US-03 | Patient | Réinitialisation du mot de passe | Recovery link, password reset and prior-session revocation |
| US-04 | Patient | Consentement à l’inscription | Signup requires accepting the displayed consent. Negative and stale-consent checks are in the API suite. |
| US-05 | Patient | Recherche d’un praticien | Browser acceptance pending |
| US-06 | Patient | Recherche d’un créneau | Browser acceptance pending |
| US-07 | Patient | Réservation d’un rendez-vous | Browser acceptance pending |
| US-08 | Patient | Confirmation de réservation | Browser acceptance pending |
| US-09 | Patient | Annulation d’un rendez-vous | Browser acceptance pending |
| US-10 | Patient | Report d’un rendez-vous | Browser acceptance pending |
| US-11 | Patient | Historique des rendez-vous | Protected appointments page access. Historical dataset and filtering still need coverage. |
| US-12 | Patient | Rappel avant le rendez-vous | Browser acceptance pending |
| US-13 | Patient | Consultation des résultats d’examens | Browser acceptance pending |
| US-14 | Patient | Téléchargement d’un document médical | Browser acceptance pending |
| US-15 | Patient | Gestion du profil patient | Browser acceptance pending |
| US-16 | Patient | Export et suppression de mes données | Browser acceptance pending |
| US-17 | Praticien | Connexion praticien avec MFA | Mailed activation, first enrolment code and protected practitioner route |
| US-18 | Praticien | Définition des disponibilités | Browser acceptance pending |
| US-19 | Praticien | Agenda multi-sites | Practitioner agenda route access. Multi-site schedule rendering still needs coverage. |
| US-20 | Praticien | Alerte d’annulation de rendez-vous | Browser acceptance pending |
| US-21 | Praticien | Blocage de créneaux et absences | Browser acceptance pending |
| US-22 | Praticien | Recherche parmi mes patients | Browser acceptance pending |
| US-23 | Praticien | Accès au dossier du patient reçu | Browser acceptance pending |
| US-24 | Praticien | Rédaction d’un compte-rendu | Browser acceptance pending |
| US-25 | Praticien | Publication d’un résultat d’examen | Browser acceptance pending |
| US-26 | Praticien | Historique des comptes-rendus | Browser acceptance pending |
| US-27 | Membre du personnel administratif | Création de comptes utilisateurs | Staff and practitioner activation through links created by the API. Staff UI account creation still needs coverage. |
| US-28 | Membre du personnel administratif | Modification et désactivation de comptes | Browser acceptance pending |
| US-29 | Membre du personnel administratif | Affectation des praticiens aux cliniques | Browser acceptance pending |
| US-30 | Membre du personnel administratif | Rendez-vous pris pour un patient | Browser acceptance pending |
| US-31 | Membre du personnel administratif | Supervision des trois cliniques | Browser acceptance pending |
| US-32 | Membre du personnel administratif | Export de statistiques anonymisées | Browser acceptance pending |

Other paired checks cover explicit stale-CSRF rejection, concurrent retry, and
session-bound writes across logout and login. All live verification requires
authorized staging credentials and evidence tied to the exact release manifest.

## Live public smoke

The staging public smoke passed six browser checks, including consent, CSRF and
anonymous authentication behavior. The production read-only smoke passed four
checks, including closed registration consent. The staging SSH attempt reached
the expected host and was refused at public-key authentication. The public checks
therefore establish the observed edge behavior without identifying the running
release digests or exercising authenticated clinical workflows.
