import os
from pathlib import Path
import subprocess
import tempfile
import unittest

WORKFLOW = Path(__file__).resolve().parents[2] / ".github/workflows/branch-policy.yml"
POLICY = "\n".join(line[10:] for line in WORKFLOW.read_text().split("        run: |\n", 1)[1].splitlines())


class BranchPolicyTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        gh = Path(directory.name) / "gh"
        gh.write_text("""#!/usr/bin/env bash
set -eu
[[ "$1" == api ]]
case "$2" in
  repos/team/repo/git/ref/heads/master)
    [[ "$ANCESTRY" != unavailable ]] || exit 1
    printf '%s\n' "$BASE_SHA"
    ;;
  "repos/team/repo/compare/$BASE_SHA...$HEAD_SHA")
    merge_base="$BASE_SHA"
    if [[ "$ANCESTRY" == stale ]]; then merge_base="$HEAD_SHA"; fi
    printf '{"base_commit":{"sha":"%s"},"merge_base_commit":{"sha":"%s"},"status":"ahead"}\n' \
      "$BASE_SHA" "$merge_base"
    ;;
  *) exit 1 ;;
esac
""")
        gh.chmod(0o700)
        self.env = {**os.environ, "PATH": f"{directory.name}:{os.environ['PATH']}",
                    "BASE_SHA": "a" * 40, "HEAD_SHA": "b" * 40, "ANCESTRY": "current",
                    "TARGET_REPOSITORY": "team/repo"}

    def test_current_master_ancestry(self):
        for evidence, head, expected in (
            ("current", "b" * 40, 0), ("stale", "b" * 40, 1),
            ("unavailable", "b" * 40, 1), ("current", "invalid", 1),
        ):
            with self.subTest(evidence=evidence, head=head):
                result = subprocess.run(
                    ["bash", "-c", POLICY],
                    env={**self.env, "ANCESTRY": evidence, "HEAD_SHA": head, "SOURCE_BRANCH": "fix/auth",
                         "TARGET_BRANCH": "master", "SOURCE_REPOSITORY": "team/repo"},
                    capture_output=True, check=False,
                )
                self.assertEqual(expected, result.returncode)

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
                    env={**self.env, "SOURCE_BRANCH": source, "TARGET_BRANCH": target,
                         "SOURCE_REPOSITORY": "other/repo" if fork else "team/repo",
                         "TARGET_REPOSITORY": "team/repo"},
                    capture_output=True, check=False,
                )
                self.assertEqual(expected, result.returncode)


if __name__ == "__main__":
    unittest.main()
