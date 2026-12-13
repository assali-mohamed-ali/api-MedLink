# Patient identity provisioning and account email recovery

Registration writes a UUID-correlated operation before calling Keycloak. A unique
active reservation prevents concurrent requests from provisioning the same normalized
address. The Keycloak identity begins disabled with the operation UUID in a reserved
username. PostgreSQL commits the patient profile, consent and Keycloak UUID before
the worker restores the ordinary username and enables the account. Email verification
still uses a single-use token. Only the request holds the plaintext password.

After an interrupted request, the worker can finish a committed profile or clean up a
disabled, unverified identity that has the operation marker, matches the address
key and has no application user record. The worker checkpoints the observed UUID
before deletion. An ambiguous creation response with no observed account uses
bounded retries. Terminal rows remain available for investigation by correlation ID.

Read this view with an approved restricted database connection:

```sql
SELECT id, user_id, state, attempts, outcome, created_at, finished_at
FROM patient_provisioning_operations
WHERE state IN ('CREATING', 'CLEANING', 'FINALIZING', 'FAILED')
ORDER BY created_at;
```

For a terminal operation, verify the exact reserved username
`medlink-registration-<operation UUID>`, expected UUID, account enablement, email
verification and database ownership. Inspect the provider's audit events in the
restricted identity console. Administrative corrections require an approved change
record with the observed facts and reviewer. Never infer ownership from the email
alone. Preserve active or ambiguous identities and escalate discrepancies. A
terminal finalization with a committed patient profile requires reconciliation of
that exact UUID before considering verification resend.

Account mail is queued in the same transaction as the corresponding token. The
worker checks purpose, expiry and whether the address still matches the account,
then sends through the configured relay in a bounded background worker, never on the
request thread. Retryable failures back off; the eighth failed attempt is terminal.
Expired, delivered and terminal rows discard encrypted payloads, and the worker
removes finished rows after seven days. A stable message ID helps correlate repeated
relay acceptance. Check `medlink.mail.outbox.pending`,
`medlink.mail.outbox.oldest.pending.seconds` and `medlink.mail.outbox.retry`; the
counter `medlink.mail.verification.outbox` records `ACCEPTED`, `EXPIRED` and
`FAILED` outcomes. Treat the result counter as relay acceptance evidence.

After an outage, allow the worker to drain eligible messages. For terminal delivery
failure, repair the relay and use the relevant product resend or recovery flow to
issue a new token. Confirm controlled delivery without copying message links or
token contents into the incident log.
