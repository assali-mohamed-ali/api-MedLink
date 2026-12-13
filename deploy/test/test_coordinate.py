import importlib.util
import json
import subprocess
import tempfile
from pathlib import Path
import unittest

MODULE = Path(__file__).resolve().parents[1] / "release" / "coordinate.py"
SPEC = importlib.util.spec_from_file_location("coordinate", MODULE)
coordinate = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(coordinate)

OWNER = "assali-mohamed-ali"
API_OLD = f"ghcr.io/{OWNER}/api-medlink@sha256:" + "1" * 64
API_NEW = f"ghcr.io/{OWNER}/api-medlink@sha256:" + "2" * 64
DASH_OLD = f"ghcr.io/{OWNER}/medlink-dashboard@sha256:" + "3" * 64
DASH_NEW = f"ghcr.io/{OWNER}/medlink-dashboard@sha256:" + "4" * 64


class FakeCluster:
    def __init__(self, current=None, deploy_behavior=None, read_behavior=None):
        self.current = dict(current or {"api": API_OLD, "dashboard": DASH_OLD})
        self.deploy_behavior = deploy_behavior or {}
        self.read_behavior = read_behavior or {}
        self.calls = []

    def __call__(self, argv):
        self.calls.append(argv)
        if argv[0] == "read":
            component = argv[1]
            if component in self.read_behavior:
                return self.read_behavior[component](self.current[component])
            return self.current[component]
        if argv[0] in ("deploy", "rollback"):
            component, image = argv[1], argv[2]
            self.current[component] = image
            behavior = self.deploy_behavior.pop(component, None)
            if behavior:
                behavior(self, image)
            return ""
        raise AssertionError(f"unexpected command {argv}")


class CoordinateTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        self.manifest = self.root / "release.json"
        self.manifest.write_text(json.dumps({
            "schema": 1, "environment": "staging",
            "api": {"commit": "a" * 40, "image": API_NEW},
            "dashboard": {"commit": "b" * 40, "image": DASH_NEW},
            "databaseMigration": "41", "identityContractSha256": "c" * 64,
            "acceptance": {},
        }))
        self.plan = self.root / "plan.json"
        self.plan.write_text(json.dumps({
            "api": {
                "deploy": ["deploy", "api", "{image}"],
                "read": ["read", "api"],
                "rollback": ["rollback", "api", "{image}"],
            },
            "dashboard": {
                "deploy": ["deploy", "dashboard", "{image}"],
                "read": ["read", "dashboard"],
            },
        }))
        self.lock = self.root / "shared" / "rollout.lock"
        self.state = self.root / "shared" / "rollout-state.json"

    def tearDown(self):
        self.directory.cleanup()

    def rollout(self, cluster, verify=None):
        return coordinate.coordinate(
            self.manifest, "evidence.json", "bundle.json", "key.pub",
            self.lock, self.state, self.plan, verify or (lambda *args: None), cluster,
        )

    def state_value(self):
        return json.loads(self.state.read_text())

    def test_deploys_api_then_dashboard_and_records_readbacks(self):
        cluster = FakeCluster()
        identifier = self.rollout(cluster)

        self.assertEqual(["read", "api"], cluster.calls[0])
        self.assertEqual(["read", "dashboard"], cluster.calls[1])
        self.assertEqual(["deploy", "api", API_NEW], cluster.calls[2])
        self.assertEqual(["read", "api"], cluster.calls[3])
        self.assertEqual(["deploy", "dashboard", DASH_NEW], cluster.calls[4])
        self.assertEqual(["read", "dashboard"], cluster.calls[5])
        state = self.state_value()
        self.assertEqual("succeeded", state["status"])
        self.assertEqual(identifier, state["manifestSha256"])
        self.assertEqual(API_NEW, state["components"]["api"]["running"])
        self.assertEqual(DASH_OLD, state["components"]["dashboard"]["previous"])

    def test_a_failed_dashboard_rolls_back_both_components(self):
        def fail(cluster, image):
            raise coordinate.RolloutError("dashboard health check failed")

        cluster = FakeCluster(deploy_behavior={"dashboard": fail})
        with self.assertRaisesRegex(coordinate.RolloutError, "rolled back dashboard; rolled back api"):
            self.rollout(cluster)

        self.assertEqual(API_OLD, cluster.current["api"])
        self.assertEqual(DASH_OLD, cluster.current["dashboard"])
        state = self.state_value()
        self.assertEqual("rolled_back", state["status"])
        self.assertIn("rolled back api", state["recovery"])

    def test_a_wrong_readback_after_api_deploy_rolls_it_back_before_dashboard(self):
        cluster = FakeCluster(read_behavior={"api": lambda image: API_OLD})
        with self.assertRaisesRegex(coordinate.RolloutError, "not running the requested image"):
            self.rollout(cluster)

        self.assertEqual(API_OLD, cluster.current["api"])
        self.assertEqual(["rollback", "api", API_OLD], cluster.calls[-2])
        self.assertNotIn("dashboard", [call[1] for call in cluster.calls if call[0] in ("deploy", "rollback")])
        self.assertEqual("rolled_back", self.state_value()["status"])

    def test_a_failed_rollback_requires_manual_recovery(self):
        phase = {"rollback": False}

        def fail_deploy(cluster, image):
            phase["rollback"] = True
            raise coordinate.RolloutError("dashboard health check failed")

        def api_read(image):
            return API_NEW if phase["rollback"] else image

        cluster = FakeCluster(
            deploy_behavior={"dashboard": fail_deploy},
            read_behavior={"api": api_read},
        )
        with self.assertRaisesRegex(coordinate.RolloutError, "rollback failed"):
            self.rollout(cluster)
        self.assertEqual("manual_recovery", self.state_value()["status"])

    def test_pair_verification_runs_under_the_lock_before_any_readback(self):
        cluster = FakeCluster()

        def reject(*args):
            raise subprocess.CalledProcessError(1, "verify-pair.py")

        with self.assertRaises(subprocess.CalledProcessError):
            self.rollout(cluster, verify=reject)
        self.assertEqual([], cluster.calls)
        self.assertFalse(self.state.exists())

    def test_two_rollouts_cannot_share_the_shared_lock(self):
        with coordinate.exclusive_lock(self.lock):
            with self.assertRaisesRegex(coordinate.RolloutError, "another staging rollout"):
                with coordinate.exclusive_lock(self.lock):
                    pass

    def test_plan_rejects_shell_commands_and_unknown_components(self):
        self.plan.write_text(json.dumps({
            "api": {"deploy": "bash deploy.sh", "read": ["read", "api"]},
            "dashboard": {"deploy": ["deploy"], "read": ["read", "dashboard"]},
        }))
        with self.assertRaisesRegex(coordinate.RolloutError, "argv list"):
            coordinate.read_plan(self.plan)
        self.plan.write_text(json.dumps({
            "api": {"deploy": ["deploy"], "read": ["read"]},
            "other": {"deploy": ["deploy"], "read": ["read"]},
        }))
        with self.assertRaisesRegex(coordinate.RolloutError, "exactly api and dashboard"):
            coordinate.read_plan(self.plan)


if __name__ == "__main__":
    unittest.main()
