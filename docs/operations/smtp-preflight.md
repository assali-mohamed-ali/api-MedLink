# SMTP deployment preflight

Run from a reviewed checkout on the deployment network. Pass a private candidate
environment file rendered by `deploy/render-env.py`. The preflight validates STARTTLS
against system CAs, checks the relay hostname, and authenticates with bounded socket
timeouts. It emits a status code and leaves server responses and credentials private.

```sh
python3 deploy/smtp_preflight.py --env-file /private/path/candidate.env
```

Run this before writing deployment files or restarting the service. If using a
server-held fallback environment, run it on the deployment host against the
existing private `.env` before applying an image change. Validate the proposed
configuration with `docker compose config -q` from the deployment directory.
A preflight failure leaves the existing app and environment in service.

For staging delivery acceptance, have the staging operator configure
`MEDLINK_SMTP_PROBE_TO` with an approved synthetic mailbox in that private file.
Run the preflight again with `--send-staging-probe`. Verify the returned probe ID
in the controlled inbox and record only the ID and outcome. Relay acceptance
is an intermediate result. Keep production probe sending disabled.
