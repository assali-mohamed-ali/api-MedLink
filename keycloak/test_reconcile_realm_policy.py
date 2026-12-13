import json
import os
import tempfile
import unittest
from pathlib import Path

from check_realm_drift import BASELINE
from reconcile_realm_policy import acquire_lock, execute, make_plan, release_lock


class PrivateRealm:
    origin = "https://keycloak.example.invalid"

    def __init__(self):
        self.policy = {"realm": "medlink", "id": "synthetic", "failureFactor": 15, "enabled": True}
        self.writes = []

    def read(self):
        return dict(self.policy)

    def write(self, fields):
        self.writes.append(dict(fields))
        self.policy.update(fields)


class ReconcileRealmPolicyTest(unittest.TestCase):
    def setUp(self):
        self.realm = PrivateRealm()
        self.baseline = json.loads(BASELINE.read_text(encoding="utf-8"))

    def test_plan_apply_idempotency_and_rollback(self):
        plan = make_plan(self.realm, self.baseline, ["failureFactor"])
        self.assertEqual([], self.realm.writes)
        self.assertEqual("applied_verified", execute(self.realm, self.baseline, plan))
        self.assertEqual("already_verified", execute(self.realm, self.baseline, plan))
        self.assertEqual("rollback_verified", execute(self.realm, self.baseline, plan, rollback=True))
        self.assertEqual([{"failureFactor": 5}, {"failureFactor": 15}], self.realm.writes)
        self.assertTrue(self.realm.policy["enabled"])

    def test_refuses_stale_plan_and_wrong_realm(self):
        plan = make_plan(self.realm, self.baseline, ["failureFactor"])
        self.realm.policy["failureFactor"] = 9
        with self.assertRaises(ValueError):
            execute(self.realm, self.baseline, plan)
        self.realm.policy.update(id="replacement", failureFactor=15)
        with self.assertRaises(ValueError):
            execute(self.realm, self.baseline, plan)
        self.assertFalse(self.realm.writes)

    def test_refuses_unmanaged_changes_and_incomplete_evidence(self):
        with self.assertRaises(ValueError):
            make_plan(self.realm, self.baseline, ["enabled"])
        del self.realm.policy["failureFactor"]
        with self.assertRaises(KeyError):
            make_plan(self.realm, self.baseline, ["failureFactor"])

    def test_exclusive_lease_refuses_a_second_operator_and_is_released(self):
        with tempfile.TemporaryDirectory() as directory:
            lock = str(Path(directory) / "maintenance.lock")
            first = acquire_lock(lock, "a" * 64)
            self.assertEqual(lock, first)
            self.assertEqual(0o600, os.stat(lock).st_mode & 0o777)
            self.assertIsNone(acquire_lock(lock, "b" * 64))
            release_lock(lock)
            self.assertIsNotNone(acquire_lock(lock, "b" * 64))
            release_lock(lock)

    def test_a_concurrent_change_to_another_managed_field_is_not_overwritten(self):
        plan = make_plan(self.realm, self.baseline, ["failureFactor"])
        other = sorted(field for field in self.realm.policy
                       if field not in {"realm", "id", "failureFactor"}
                       and type(self.realm.policy[field]) is type(self.baseline.get(field)))
        self.assertTrue(other, "the synthetic realm needs another managed field")
        field = other[0]
        changed = not self.realm.policy[field] if isinstance(self.realm.policy[field], bool) else self.realm.policy[field]
        self.realm.policy[field] = changed
        execute(self.realm, self.baseline, plan)
        self.assertEqual(changed, self.realm.policy[field])

    def test_refuses_changes_to_approved_targets_and_failed_readback(self):
        plan = make_plan(self.realm, self.baseline, ["failureFactor"])
        self.realm.write = lambda _: None
        with self.assertRaises(ValueError):
            execute(self.realm, self.baseline, plan)
        plan["after"]["failureFactor"] = 10
        with self.assertRaises(ValueError):
            execute(self.realm, self.baseline, plan)


if __name__ == "__main__":
    unittest.main()
