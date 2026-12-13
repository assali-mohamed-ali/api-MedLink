# Staging fixtures

The optional `staging-fixtures` profile creates two synthetic patient accounts,
a practitioner, an administrative staff account, a fixture clinic and specialty,
and a practitioner slot. It uses the application's registration and invitation
services. This exercises consent, Keycloak UUID matching, email verification and
staff activation. After activation, staff and practitioner sign-in still requires
authenticator enrolment.

Use the existing staging settings and a dedicated domain whose four fixture
mailboxes are controlled by the staging team. The profile checks the staging
profile and both configured staging URLs before opening its fixture lock. Keep
the disposable or staging service isolated from production networks and credentials.
Confirm the database and realm targets from the approved staging configuration.

Supply the following through the approved staging secret injection procedure for
a one-off staging application container with no published ports:

- Activate the `staging,staging-fixtures` profiles and supply the staging
  `APP_PUBLIC_URL=https://staging.med-l.ink` value to the container as an environment
  variable. Set `STAGING_FIXTURE_APPROVED=true` for that container.
- Set `STAGING_FIXTURE_MAIL_DOMAIN` to the controlled domain and
  `STAGING_FIXTURE_SLOT_DATE` to the agreed clinic date in ISO format. Use the same
  date on subsequent runs to verify the existing slot.
- Supply distinct generated `STAGING_FIXTURE_PATIENT_PASSWORD` and
  `STAGING_FIXTURE_ALTERNATE_PASSWORD` credentials for the two patients from staging
  secrets. The provider stores the credentials. The fixture database stores profiles.
- Watch for the fixture identity, profile and schedule verification log entry.
  Stop the one-off container and remove its injected secrets. Use the controlled
  inboxes to verify and activate the accounts. Record only the results.

The mailbox locals are `medlink-fixture-patient`, `medlink-fixture-alternate`,
`medlink-fixture-practitioner` and `medlink-fixture-staff`. Activate the
practitioner and staff through their emailed invitations. Complete MFA during test
sign-in. Existing matching identities and appointments are preserved. A mismatched
UUID, group or fixture schedule stops execution, allowing the operator to
investigate the conflict. Set `STAGING_FIXTURE_VERIFY_ONLY=true` with the same
domain and date to run only the integrity checks. The verify-only mode requires no
patient passwords.

Book and cancel the synthetic slot through the application when exercising the
appointment lifecycle. The seed preserves the current slot state on re-execution.
Run wider clinical scenarios against the dedicated fixture accounts, with
synthetic test input.
