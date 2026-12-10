"""Verify SMTP configuration and optionally submit one staging delivery probe."""
import argparse
from email.message import EmailMessage
from email.utils import parseaddr
import json
import os
from pathlib import Path
import secrets
import smtplib
import ssl

TIMEOUT_SECONDS = 8


def required(env, name):
    value = env.get(name, "")
    if not value.strip() or any(char in value for char in "\r\n"):
        raise ValueError("Invalid SMTP configuration")
    return value


def mailbox(value):
    address = parseaddr(value)[1]
    if address.count("@") != 1 or any(char.isspace() for char in address):
        raise ValueError("Invalid SMTP mailbox")
    return address


def preflight(env, send_probe, client_factory=smtplib.SMTP):
    try:
        host = required(env, "MAIL_HOST")
        port = int(required(env, "MAIL_PORT"))
        if not 1 <= port <= 65535:
            raise ValueError("Invalid SMTP port")
        username = required(env, "MAIL_USERNAME")
        password = required(env, "MAIL_PASSWORD")
        sender = mailbox(required(env, "MAIL_FROM"))
        if send_probe:
            if env.get("SPRING_PROFILES_ACTIVE") != "staging":
                return {"status": "probe_requires_staging"}
            recipient = mailbox(required(env, "MEDLINK_SMTP_PROBE_TO"))
    except ValueError:
        return {"status": "missing_or_invalid_configuration"}

    try:
        with client_factory(host, port, timeout=TIMEOUT_SECONDS) as client:
            client.ehlo()
            try:
                client.starttls(context=ssl.create_default_context())
            except (smtplib.SMTPNotSupportedError, ssl.SSLError):
                return {"status": "tls_failed"}
            client.ehlo()
            client.login(username, password)
            if not send_probe:
                return {"status": "authenticated"}

            probe_id = secrets.token_hex(12)
            message = EmailMessage()
            message["From"] = sender
            message["To"] = recipient
            message["Subject"] = f"MedLink staging SMTP probe {probe_id}"
            message.set_content("Confirm receipt of this synthetic staging delivery probe.")
            client.send_message(message, from_addr=sender, to_addrs=[recipient])
            return {"status": "relay_accepted", "probe_id": probe_id}
    except smtplib.SMTPAuthenticationError:
        return {"status": "authentication_failed"}
    except smtplib.SMTPRecipientsRefused as error:
        status = "temporary_relay_failure" if any(400 <= v[0] < 500 for v in error.recipients.values()) else "delivery_rejected"
        return {"status": status}
    except smtplib.SMTPResponseException as error:
        status = "temporary_relay_failure" if 400 <= error.smtp_code < 500 else "delivery_rejected"
        return {"status": status}
    except (smtplib.SMTPException, OSError):
        return {"status": "relay_unavailable"}



def read_settings(path):
    keys = {"MAIL_HOST", "MAIL_PORT", "MAIL_USERNAME", "MAIL_PASSWORD", "MAIL_FROM",
            "SPRING_PROFILES_ACTIVE", "MEDLINK_SMTP_PROBE_TO"}
    settings = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        key, found, value = line.partition("=")
        if found and key in keys:
            if key in settings:
                raise ValueError("Duplicate SMTP setting")
            if value.startswith(("'", '"')):
                if len(value) < 2 or value[-1] != value[0]:
                    raise ValueError("Malformed SMTP setting")
                value = value[1:-1]
            settings[key] = value
    return settings

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--env-file", type=Path)
    parser.add_argument("--send-staging-probe", action="store_true")
    options = parser.parse_args()
    try:
        settings = read_settings(options.env_file) if options.env_file is not None else os.environ
        result = preflight(settings, options.send_staging_probe)
    except (OSError, ValueError):
        result = {"status": "missing_or_invalid_configuration"}
    print(json.dumps(result))
    return 0 if result["status"] in {"authenticated", "relay_accepted"} else 1


if __name__ == "__main__":
    raise SystemExit(main())
