import copy
import importlib.util
from pathlib import Path
import unittest

MODULE = Path(__file__).resolve().parents[1] / "release" / "verify-pair.py"
SPEC = importlib.util.spec_from_file_location("verify_pair", MODULE)
verify_pair = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(verify_pair)


class ReleasePairTest(unittest.TestCase):
    def setUp(self):
        self.report_hash = "c" * 64
        self.manifest = {
            "schema": 1, "environment": "staging", "databaseMigration": "40",
            "identityContractSha256": "b" * 64,
        }
        for name, (_, image, _) in verify_pair.REPOSITORIES.items():
            self.manifest[name] = {
                "commit": "e" * 40,
                "image": f"ghcr.io/{verify_pair.OWNER}/{image}@sha256:" + "d" * 64,
            }
        self.manifest["acceptance"] = {
            **copy.deepcopy(self.manifest), "evidenceSha256": self.report_hash, "runner": "real-chromium",
            "outcome": "passed", "stories": list(verify_pair.STORIES), "roles": list(verify_pair.ROLES),
        }

    def test_accepts_matching_staging_runtime_pair(self):
        verify_pair.check_pair(self.manifest, self.report_hash)

    def test_rejects_previous_acceptance_for_a_different_dashboard_digest(self):
        self.manifest["acceptance"]["dashboard"]["image"] = (
            self.manifest["dashboard"]["image"].replace("d" * 64, "f" * 64)
        )
        with self.assertRaisesRegex(ValueError, "dashboard acceptance pair mismatch"):
            verify_pair.check_pair(self.manifest, self.report_hash)

    def test_rejects_older_api_commit_even_when_the_images_match(self):
        self.manifest["acceptance"]["api"]["commit"] = "0" * 40
        with self.assertRaisesRegex(ValueError, "api acceptance pair mismatch"):
            verify_pair.check_pair(self.manifest, self.report_hash)

    def test_requires_the_exact_report_and_all_stories(self):
        with self.assertRaisesRegex(ValueError, "complete real-browser"):
            verify_pair.check_pair(self.manifest, "0" * 64)
        self.manifest["acceptance"]["stories"].pop()
        with self.assertRaisesRegex(ValueError, "complete real-browser"):
            verify_pair.check_pair(self.manifest, self.report_hash)

    def test_rejects_duplicate_manifest_keys(self):
        with self.assertRaisesRegex(ValueError, "duplicate manifest field"):
            verify_pair.unique_keys([("api", 1), ("api", 2)])


if __name__ == "__main__":
    unittest.main()
