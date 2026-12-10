import copy
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from check_realm_drift import BASELINE, find_drift


class RealmDriftTest(unittest.TestCase):
    def setUp(self):
        self.origin = "https://example.invalid"
        self.expected = json.loads(BASELINE.read_text(encoding="utf-8"))
        self.observed = copy.deepcopy(self.expected)
        self.observed.pop("users")
        self.observed["defaultGroups"] = []
        for role in self.observed["roles"]["realm"]:
            role["composite"] = False
        for group in self.observed["groups"]:
            group.update({"clientRoles": {}, "subGroups": [], "subGroupCount": 0})
        bff = self.observed["clients"][0]
        bff["rootUrl"] = self.origin
        bff["redirectUris"] = [self.origin + "/login/oauth2/code/keycloak"]

    def test_matching_contract_ignores_credentials_and_extra_builtin_roles(self):
        self.observed["clients"][0]["secret"] = "synthetic-secret-to-ignore"
        self.observed["roles"]["realm"].append({"name": "offline_access"})
        self.assertEqual([], find_drift(self.expected, self.observed, self.origin))

    def test_rejects_role_and_client_drift(self):
        self.observed["groups"][0]["clientRoles"] = {"realm-management": ["manage-users"]}
        self.observed["defaultGroups"] = ["/patients"]
        self.observed["clients"][0]["publicClient"] = True
        self.observed["clients"][0]["protocolMappers"] = []
        self.assertEqual(
            ["clients.medlink-bff.publicClient", "clients.medlink-bff.realm-roles.config",
             "clients.medlink-bff.realm-roles.protocol", "clients.medlink-bff.realm-roles.protocolMapper",
             "groups.administrative-staff.realm-management", "realm.defaultGroups"],
            find_drift(self.expected, self.observed, self.origin),
        )

    def test_rejects_missing_or_malformed_evidence(self):
        for key, value in (("defaultGroups", None), ("clients", {}), ("groups", None),
                           ("roles", []), ("clients", [self.observed["clients"][0]] * 2)):
            with self.subTest(key=key, value=value):
                export = {**self.observed, key: value}
                with self.assertRaises((ValueError, KeyError, TypeError)):
                    find_drift(self.expected, export, self.origin)
        del self.observed["defaultGroups"]
        with self.assertRaises(KeyError):
            find_drift(self.expected, self.observed, self.origin)

    def test_detects_omitted_definitions_and_unexpected_groups(self):
        self.observed["roles"]["realm"].pop()
        self.observed["roles"]["realm"][0]["composite"] = True
        self.observed["clients"].pop()
        self.observed["groups"][0]["subGroups"] = [{"name": "synthetic-child"}]
        del self.observed["groups"][1]["realmRoles"]
        fields = find_drift(self.expected, self.observed, self.origin)
        self.assertIn("clients.medlink-admin", fields)
        self.assertIn("groups.administrative-staff.subGroups", fields)
        self.assertIn("groups.practitioners.realmRoles", fields)
        self.assertEqual(2, len([field for field in fields if field.startswith("roles.")]))

    def test_requires_explicit_group_mapping_and_subgroup_evidence(self):
        for field in ("clientRoles", "subGroups"):
            with self.subTest(field=field):
                export = copy.deepcopy(self.observed)
                export["groups"][0].pop("subGroupCount")
                export["groups"][0].pop(field)
                with self.assertRaises((KeyError, ValueError)):
                    find_drift(self.expected, export, self.origin)

    def test_boolean_and_integer_fields_require_the_contract_type(self):
        self.observed["eventsEnabled"] = int(self.expected["eventsEnabled"])
        self.observed["clients"][0]["publicClient"] = int(self.expected["clients"][0]["publicClient"])
        self.assertEqual(["clients.medlink-bff.publicClient", "realm.eventsEnabled"],
                         find_drift(self.expected, self.observed, self.origin))

    def test_requires_composite_evidence_for_medlink_roles(self):
        del self.observed["roles"]["realm"][0]["composite"]
        with self.assertRaises(KeyError):
            find_drift(self.expected, self.observed, self.origin)

    def test_accepts_explicit_child_count_and_rejects_malformed_group_sections(self):
        group = self.observed["groups"][0]
        del group["subGroups"]
        self.assertEqual([], find_drift(self.expected, self.observed, self.origin))
        for field, invalid in (("subGroupCount", False), ("subGroupCount", -1),
                               ("clientRoles", []), ("clientRoles", {"synthetic": None})):
            with self.subTest(field=field, invalid=invalid):
                export = copy.deepcopy(self.observed)
                export["groups"][0][field] = invalid
                with self.assertRaises(ValueError):
                    find_drift(self.expected, export, self.origin)

    def test_cli_reports_paths_without_exported_values(self):
        self.observed["passwordPolicy"] = "synthetic-unexpected-value"
        with tempfile.TemporaryDirectory() as path:
            snapshot = Path(path) / "snapshot.json"
            snapshot.write_text(json.dumps(self.observed), encoding="utf-8")
            result = subprocess.run(
                [sys.executable, str(BASELINE.with_name("check_realm_drift.py")), str(snapshot),
                 "--bff-base-url", self.origin], capture_output=True, text=True, check=False,
            )
        self.assertEqual(1, result.returncode)
        self.assertEqual({"status": "drift", "fields": ["realm.passwordPolicy"]}, json.loads(result.stdout))


if __name__ == "__main__":
    unittest.main()
