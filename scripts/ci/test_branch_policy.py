import os
from pathlib import Path
import subprocess
import unittest

WORKFLOW = Path(__file__).resolve().parents[2] / ".github/workflows/branch-policy.yml"
POLICY = "\n".join(line[10:] for line in WORKFLOW.read_text().split("        run: |\n", 1)[1].splitlines())


class BranchPolicyTest(unittest.TestCase):
    def test_routes(self):
        for source, target, fork, expected in (
            ("feat/auth", "master", False, 0), ("fix/auth", "master", False, 0),
            ("core/auth", "master", False, 0), ("docs/auth", "master", True, 0),
            ("chore/auth", "master", False, 0), ("epic/auth", "master", False, 0),
            ("dependabot/npm/upgrade", "master", False, 0),
            ("master", "staging", False, 0), ("staging", "prod", False, 0),
            ("master", "staging", True, 1), ("staging", "prod", True, 1),
            ("feat/auth", "staging", False, 1), ("fix/auth", "staging", False, 1),
            ("feat/auth", "prod", False, 1), ("master", "prod", False, 1),
            ("release-please--branches--prod", "prod", False, 1),
            ("feat", "master", False, 1), ("", "master", False, 1),
        ):
            with self.subTest(source=source, target=target, fork=fork):
                result = subprocess.run(
                    ["bash", "-c", POLICY],
                    env={**os.environ, "SOURCE_BRANCH": source, "TARGET_BRANCH": target,
                         "SOURCE_REPOSITORY": "other/repo" if fork else "team/repo",
                         "TARGET_REPOSITORY": "team/repo"},
                    capture_output=True, check=False,
                )
                self.assertEqual(expected, result.returncode)


if __name__ == "__main__":
    unittest.main()
