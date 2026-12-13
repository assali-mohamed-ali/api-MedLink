"""Compare a private partial realm export with the versioned MedLink contract."""
import argparse
import json
from pathlib import Path
from urllib.parse import urlsplit

BASELINE = Path(__file__).with_name("realm-medlink.json")
REALM_FIELDS = (
    "realm", "enabled", "sslRequired", "registrationAllowed", "loginWithEmailAllowed",
    "editUsernameAllowed", "duplicateEmailsAllowed", "resetPasswordAllowed", "verifyEmail",
    "bruteForceProtected", "failureFactor", "permanentLockout", "waitIncrementSeconds",
    "maxFailureWaitSeconds", "passwordPolicy", "accessTokenLifespan",
    "ssoSessionIdleTimeout", "ssoSessionMaxLifespan", "eventsEnabled", "adminEventsEnabled",
    "adminEventsDetailsEnabled",
)
CLIENT_FIELDS = (
    "enabled", "protocol", "publicClient", "clientAuthenticatorType", "standardFlowEnabled",
    "implicitFlowEnabled", "directAccessGrantsEnabled", "serviceAccountsEnabled",
)


def named(items, field):
    if not isinstance(items, list):
        raise ValueError("Expected an array")
    result = {}
    for item in items:
        name = item[field]
        if not isinstance(name, str) or not name or name in result:
            raise ValueError("Invalid or duplicate name")
        result[name] = item
    return result


def string_list(value):
    if not isinstance(value, list) or not all(isinstance(item, str) and item for item in value):
        raise ValueError("Expected a string array")
    return value


def compare_fields(drift, prefix, observed, expected, fields):
    for field in fields:
        actual = observed.get(field)
        if field not in observed or type(actual) is not type(expected[field]) or actual != expected[field]:
            drift.append(f"{prefix}.{field}")


def find_drift(expected, observed, bff_base_url):
    drift = []
    compare_fields(drift, "realm", observed, expected, REALM_FIELDS)
    if string_list(observed["defaultGroups"]):
        drift.append("realm.defaultGroups")

    actual_roles = named(observed["roles"]["realm"], "name")
    for role in expected["roles"]["realm"]:
        name = role["name"]
        if name not in actual_roles:
            drift.append(f"roles.{name}")
            continue
        composite = actual_roles[name]["composite"]
        if not isinstance(composite, bool):
            raise ValueError("Invalid realm-role composite flag")
        if composite:
            drift.append(f"roles.{name}")

    actual_groups = named(observed["groups"], "name")
    for group in expected["groups"]:
        name = group["name"]
        if name not in actual_groups:
            drift.append(f"groups.{name}")
            continue
        actual = actual_groups[name]
        if "realmRoles" not in actual or sorted(string_list(actual["realmRoles"])) != sorted(group["realmRoles"]):
            drift.append(f"groups.{name}.realmRoles")
        if "subGroups" not in actual and "subGroupCount" not in actual:
            raise ValueError("Subgroup evidence is missing")
        count = actual.get("subGroupCount", 0)
        if type(count) is not int or count < 0:
            raise ValueError("Invalid subgroup count")
        children = named(actual.get("subGroups", []), "name")
        if children or count:
            drift.append(f"groups.{name}.subGroups")
        client_roles = actual["clientRoles"]
        if not isinstance(client_roles, dict):
            raise ValueError("Invalid group client-role mappings")
        for roles in client_roles.values():
            string_list(roles)
        if client_roles.get("realm-management"):
            drift.append(f"groups.{name}.realm-management")

    actual_clients = named(observed["clients"], "clientId")
    for client in expected["clients"]:
        client_id = client["clientId"]
        path = f"clients.{client_id}"
        if client_id not in actual_clients:
            drift.append(path)
            continue
        actual = actual_clients[client_id]
        compare_fields(drift, path, actual, client, CLIENT_FIELDS)
        if client_id == "medlink-bff":
            compare_fields(drift, path, actual, client, ("baseUrl", "frontchannelLogout"))
            if actual.get("rootUrl") != bff_base_url:
                drift.append(f"{path}.rootUrl")
            if actual.get("redirectUris") != [f"{bff_base_url}/login/oauth2/code/keycloak"]:
                drift.append(f"{path}.redirectUris")
            if actual.get("webOrigins") != client["webOrigins"]:
                drift.append(f"{path}.webOrigins")
            expected_mapper = named(client["protocolMappers"], "name")["realm-roles"]
            actual_mapper = named(actual.get("protocolMappers", []), "name").get("realm-roles", {})
            compare_fields(drift, f"{path}.realm-roles", actual_mapper, expected_mapper,
                           ("protocol", "protocolMapper", "config"))
    return sorted(drift)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("snapshot", type=Path, help="private partial export with clients, groups and roles")
    parser.add_argument("--bff-base-url", required=True, help="approved HTTPS origin of the MedLink BFF")
    parser.add_argument("--default-groups-json", type=Path,
                        help="private GET default-groups response captured with the partial export")
    args = parser.parse_args()
    try:
        origin = urlsplit(args.bff_base_url)
        if (origin.scheme != "https" or not origin.hostname or origin.username or origin.password
                or origin.path not in ("", "/") or origin.query or origin.fragment):
            raise ValueError("Expected HTTPS BFF origin")
        expected = json.loads(BASELINE.read_text(encoding="utf-8"))
        observed = json.loads(args.snapshot.read_text(encoding="utf-8"))
        if args.default_groups_json is not None:
            groups = named(json.loads(args.default_groups_json.read_text(encoding="utf-8")), "id")
            paths = string_list([group["path"] for group in groups.values()])
            if "defaultGroups" in observed and sorted(string_list(observed["defaultGroups"])) != sorted(paths):
                raise ValueError("Conflicting default group evidence")
            observed["defaultGroups"] = paths
        drift = find_drift(expected, observed, args.bff_base_url.rstrip("/"))
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        # Exported values, credentials and local file paths must stay out of logs.
        print(json.dumps({"status": "invalid_input"}))
        return 2
    print(json.dumps({"status": "drift" if drift else "consistent", "fields": drift}))
    return 1 if drift else 0


if __name__ == "__main__":
    raise SystemExit(main())
