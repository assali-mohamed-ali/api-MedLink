# Production bootstrap and release evidence

Production authorization belongs to the release and identity owners. Keep the GitHub
production environments on hold. Follow development branches → master → staging →
prod. Before any production change, obtain separate approval for the exact signed
release pair and the bootstrap maintenance window. Record the ticket, approvers,
operators and UTC time in the restricted operating log.

## Preparation

1. Verify the staging acceptance report covers all application roles and US-01
   through US-32 using Chromium against the running, digest-pinned pair. Make sure
   the report records the two readbacks, Flyway version and private identity contract
   result. Use the acceptance report hash in the signed release manifest. Compare the
   release pair and verify provenance using [release pair verification](release-pair.md).
2. Verify a compatible previous pair is available by digest. Check both its read
   compatibility with the new Flyway schema and its compatibility with the current
   Keycloak realm. Rehearse image rollback and recovery on disposable dependencies.
   Treat database restoration as a separately approved operation with explicit
   recovery point, write-loss review and incident ownership.
3. Restore the encrypted PostgreSQL application and Keycloak backups and encrypted
   document backups to an isolated environment using [backup and restore](backup-restore.md).
   Check database constraints, an identity/profile UUID join, API readiness, and an
   owner-authorized document download. Compare document integrity against the
   backup inventory and record recovery time and recovery point.
4. Inspect a private realm export and conventional authenticated readbacks using
   the [Keycloak drift procedure](keycloak-realm.md). Include the app group-to-role
   mapping, username edit permission, unique email policy, password policy, default
   groups, redirect URIs and minimum admin-client permissions. Freeze other realm
   writes during any approved apply or rollback. Keep exports in restricted storage.
5. Confirm staging and production Vault roles are bound to their approved workflow
   subjects and each role reads only its own mount paths. Check SMTP configuration
   in the approved Vault path, run the existing TLS/authenticated preflight and send
   only to an approved controlled recipient. Record receipt without link or token
   contents. See [Vault operations](vault.md).
6. Check internal readiness and liveness, dependency metrics, pending mail age,
   terminal provisioning outcomes and an approved Alertmanager route. Confirm
   receipt of an agreed synthetic alert and its resolution before opening traffic.

## Staff invitation and activation

Use an approved named staff account with the administrative application role for
subsequent invitations. The first production staff identity requires an identity
operator with audited access to the production realm. The operator and a second
reviewer must first validate the exact approved recipient, the corresponding
application role, and whether a matching identity or profile already exists.
Use an approved first-staff ceremony with verified mailbox ownership and a secure,
one-time credential handoff. An existing match requires UUID and role reconciliation
before continuing. Preserve prior identities and records.

Once an approved staff member completes MFA, use the application account management
flow to invite the remaining approved staff and practitioners. Verify reference data
and the relevant specialty and clinic assignments before practitioner invitations.
Use a private list of approved recipients and compare exact identity and database UUID
on every retry. For a matching unactivated account, use activation resend. An active
matching account is already complete. Conflicting addresses, role mismatches, or
missing application records require an incident review before further writes.

The approved recipient opens the single-use link through the application, chooses
their password, and completes authenticator enrolment before accessing a protected
staff route. Record timestamp, application UUID, assigned role, activation state,
MFA verification and reviewer without recording any password, activation URL, token,
QR secret or recovery code. Record initial-staff permission use in the identity audit
trail. Keep the public patient signup decision independent and use the documented
product and legal approval for opening it.

## Evidence model

| Check | Implemented evidence | Local or CI evidence | Live status |
| --- | --- | --- | --- |
| Invitation, activation and MFA | Application endpoints and outbox | Retain exact-run results with the release record | Operator evidence required |
| First approved staff | Operator procedure | Dry run against a disposable realm required | Pending authorized ceremony |
| Realm, Vault and SMTP | Versioned realm, drift checker, Vault role definitions and SMTP preflight | Retain command results and scope with the release record | Private readback and controlled delivery pending |
| Monitoring and recovery | Health probes, metrics and backup procedures | Retain paired restore evidence, including documents | Alert receipt and off-host restore pending |
| Rollback | Paired procedure and digest readback | Rehearse on current migration and identity contract | Approved maintenance window required |

This procedure prepares the bootstrap. The first-staff ceremony and production
verification require the authorized production operators.
