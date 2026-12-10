import smtplib
import ssl
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import MagicMock

from smtp_preflight import preflight, read_settings

CONFIG = {
    "MAIL_HOST": "relay.example.invalid", "MAIL_PORT": "587",
    "MAIL_USERNAME": "synthetic", "MAIL_PASSWORD": "synthetic-value",
    "MAIL_FROM": "MedLink <relay@example.invalid>",
    "SPRING_PROFILES_ACTIVE": "staging", "MEDLINK_SMTP_PROBE_TO": "inbox@example.invalid",
}


class PreflightTests(unittest.TestCase):
    def setUp(self):
        self.client = MagicMock()
        self.factory = MagicMock()
        self.factory.return_value.__enter__.return_value = self.client

    def test_requires_valid_config_and_allows_probe_only_in_staging(self):
        self.assertEqual("missing_or_invalid_configuration", preflight({}, False, self.factory)["status"])
        self.assertEqual("probe_requires_staging",
                         preflight({**CONFIG, "SPRING_PROFILES_ACTIVE": "prod"}, True, self.factory)["status"])
        self.factory.assert_not_called()

    def test_checks_tls_hostname_and_authentication_without_sending_by_default(self):
        self.assertEqual({"status": "authenticated"}, preflight(CONFIG, False, self.factory))
        tls = self.client.starttls.call_args.kwargs["context"]
        self.assertTrue(tls.check_hostname)
        self.assertEqual(ssl.CERT_REQUIRED, tls.verify_mode)
        self.client.login.assert_called_once_with(CONFIG["MAIL_USERNAME"], CONFIG["MAIL_PASSWORD"])
        self.client.send_message.assert_not_called()

    def test_submits_one_synthetic_message_to_the_controlled_mailbox(self):
        report = preflight(CONFIG, True, self.factory)
        self.assertEqual("relay_accepted", report["status"])
        self.client.send_message.assert_called_once()
        call = self.client.send_message.call_args
        self.assertEqual([CONFIG["MEDLINK_SMTP_PROBE_TO"]], call.kwargs["to_addrs"])
        self.assertIn(report["probe_id"], call.args[0]["Subject"])

    def test_reads_only_smtp_fields_without_expanding_file_contents(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / ".env"
            path.write_text("MAIL_PASSWORD='$(echo synthetic)#value'\nKEYCLOAK_ADMIN_PASSWORD=unused\n")
            self.assertEqual({"MAIL_PASSWORD": "$(echo synthetic)#value"}, read_settings(path))
            path.write_text("MAIL_HOST=first\nMAIL_HOST=second\n")
            with self.assertRaises(ValueError):
                read_settings(path)

    def test_classifies_failures_without_server_responses_or_credentials(self):
        for method, error, expected in (
            ("starttls", ssl.SSLCertVerificationError("private response"), "tls_failed"),
            ("login", smtplib.SMTPAuthenticationError(535, b"private response"), "authentication_failed"),
            ("send_message", smtplib.SMTPDataError(451, b"private response"), "temporary_relay_failure"),
            ("send_message", smtplib.SMTPDataError(550, b"private response"), "delivery_rejected"),
        ):
            with self.subTest(method=method, expected=expected):
                operation = getattr(self.client, method)
                operation.side_effect = error
                self.assertEqual({"status": expected}, preflight(CONFIG, True, self.factory))
                operation.side_effect = None


if __name__ == "__main__":
    unittest.main()
