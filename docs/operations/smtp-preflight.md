# SMTP deployment preflight

Run from a reviewed checkout on the deployment network. Pass a private candidate
environment file rendered by `deploy/render-env.py`. The preflight validates STARTTLS
against system CAs, checks the relay hostname, and authenticates with bounded socket
timeouts. It emits a status code and leaves server responses and credentials private.

```sh
python3 deploy/smtp_preflight.py --env-file /private/path/candidate.env
```

The deploy action runs this on the deployment host using a private temporary
directory before copying live configuration. It uses freshly rendered Vault
settings. A preflight failure leaves the existing app and environment in service.

For staging delivery acceptance, have the staging operator configure
`MEDLINK_SMTP_PROBE_TO` with an approved synthetic mailbox in that private file.
Run the preflight again with `--send-staging-probe`. Verify the returned probe ID
in the controlled inbox and record only the ID and outcome. Relay acceptance
is an intermediate result. Keep production probe sending disabled.


## Recover deployment configuration

The deployment host validates the candidate Compose configuration and pulls its
immutable API image before activating files. It records the previous live
configuration in a private `.medlink-rollback.*` directory. A failure during
file replacement restores the files already touched.

After rollout starts, a failed health check requires operator review. Check the
running image, service state, and applied Flyway migrations before restoring the
configuration. Restore the private snapshot only after confirming the previous
image and credentials still match the database and identity provider. Follow
the database recovery procedure when a migration is incompatible with the
previous image. Keep snapshots private and remove obsolete copies under the
deployment host's secret-retention policy.
