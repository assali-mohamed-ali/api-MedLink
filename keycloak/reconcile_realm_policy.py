"""Plan and apply bounded MedLink realm policy changes using an operator's admin token."""
import argparse
import hashlib
import hmac
import json
import os
import socket
from datetime import datetime, timezone
from pathlib import Path
from urllib.error import URLError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

from check_realm_drift import BASELINE, REALM_FIELDS

# Username editing depends on administrative user-profile updates. Changes to the
# realm identifier, status, clients, roles or assignments require separate review.
MANAGED_FIELDS = set(REALM_FIELDS) - {"realm", "enabled", "editUsernameAllowed"}


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *_):
        return None


class RealmAdmin:
    def __init__(self, origin, token):
        url = urlsplit(origin)
        loopback = url.scheme == "http" and url.hostname in {"localhost", "127.0.0.1", "::1"}
        if (url.scheme != "https" and not loopback or not url.hostname or url.username or url.password
                or url.path not in ("", "/") or url.query or url.fragment or not token):
            raise ValueError("Invalid private Keycloak administration endpoint")
        self.origin = origin.rstrip("/")
        self.token = token
        self.opener = build_opener(NoRedirect())

    def read(self):
        return self.request()

    def write(self, values):
        self.request(values)

    def request(self, values=None):
        payload = json.dumps(values).encode() if values is not None else None
        request = Request(self.origin + "/admin/realms/medlink", data=payload, method="PUT" if payload else "GET",
                          headers={"Authorization": "Bearer " + self.token, "Content-Type": "application/json"})
        with self.opener.open(request, timeout=15) as response:
            if payload is not None:
                if response.status != 204:
                    raise ValueError("Unexpected update status")
                return None
            return json.load(response)


def digest(encoded):
    return hashlib.sha256(encoded).hexdigest()


def acquire_lock(path, plan_digest):
    """Take an exclusive operator lease; a second apply or rollback must refuse."""
    lease = {"host": socket.gethostname(), "pid": os.getpid(),
             "started": datetime.now(timezone.utc).isoformat(), "planSha256": plan_digest}
    try:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except FileExistsError:
        return None
    with os.fdopen(fd, "wb") as output:
        output.write(json.dumps(lease, sort_keys=True).encode())
    return path


def release_lock(path):
    try:
        os.unlink(path)
    except FileNotFoundError:
        pass


def current_values(realm, fields, baseline):
    if realm["realm"] != baseline["realm"] or not isinstance(realm["id"], str) or not realm["id"]:
        raise ValueError("Unexpected realm identity")
    result = {}
    for field in sorted(fields):
        actual = realm[field]
        if type(actual) is not type(baseline[field]):
            raise ValueError("Invalid realm policy evidence")
        result[field] = actual
    return result


def make_plan(admin, baseline, fields):
    if not fields or not set(fields) <= MANAGED_FIELDS:
        raise ValueError("Select only managed realm fields")
    realm = admin.read()
    current = current_values(realm, fields, baseline)
    before = {field: actual for field, actual in current.items() if actual != baseline[field]}
    return {"origin": admin.origin, "realm_id": realm["id"], "before": before,
            "after": {field: baseline[field] for field in before}}


def execute(admin, baseline, plan, rollback=False):
    before, after = plan["before"], plan["after"]
    if (plan["origin"] != admin.origin or not isinstance(before, dict) or not isinstance(after, dict)
            or before.keys() != after.keys() or not before.keys() <= MANAGED_FIELDS
            or any(value != baseline[field] or type(value) is not type(baseline[field])
                   or type(before[field]) is not type(value) for field, value in after.items())):
        raise ValueError("Plan does not match the versioned policy")
    realm = admin.read()
    if realm["id"] != plan["realm_id"]:
        raise ValueError("Plan realm identity changed")
    current = current_values(realm, before, baseline)
    expected, desired = (after, before) if rollback else (before, after)
    if current == desired:
        return "already_verified"
    if current != expected:
        raise ValueError("Realm changed after plan was generated")
    admin.write(desired)
    updated = admin.read()
    if updated["id"] != plan["realm_id"] or current_values(updated, desired, baseline) != desired:
        raise ValueError("Realm policy readback differed from the approved plan")
    return "rollback_verified" if rollback else "applied_verified"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--origin", required=True)
    commands = parser.add_subparsers(dest="mode", required=True)
    plan_command = commands.add_parser("plan")
    plan_command.add_argument("file", type=Path)
    plan_command.add_argument("--field", choices=sorted(MANAGED_FIELDS), action="append", required=True)
    for name in ("apply", "rollback"):
        command = commands.add_parser(name)
        command.add_argument("file", type=Path)
        command.add_argument("--approved-sha256", required=True)
        command.add_argument("--lock-file", type=Path, required=True,
                             help="exclusive maintenance lease, on the authorized operator host")
    args = parser.parse_args()
    lock = None
    try:
        admin = RealmAdmin(args.origin, os.environ["MEDLINK_KEYCLOAK_OPERATOR_TOKEN"])
        baseline = json.loads(BASELINE.read_text(encoding="utf-8"))
        if args.mode == "plan":
            plan = make_plan(admin, baseline, args.field)
            encoded = json.dumps(plan, sort_keys=True, separators=(",", ":")).encode()
            fd = os.open(args.file, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "wb") as output:
                output.write(encoded)
            status = "planned"
        else:
            encoded = args.file.read_bytes()
            if not hmac.compare_digest(digest(encoded), args.approved_sha256):
                raise ValueError("Plan approval digest mismatch")
            lock = acquire_lock(args.lock_file, digest(encoded))
            if lock is None:
                print(json.dumps({"status": "locked"}))
                return 1
            plan = json.loads(encoded)
            status = execute(admin, baseline, plan, rollback=args.mode == "rollback")
        print(json.dumps({"status": status, "sha256": digest(encoded), "fields": sorted(plan["after"])}))
        return 0
    except (KeyError, OSError, TypeError, ValueError, URLError):
        # Neither provider responses nor snapshot values enter logs.
        print(json.dumps({"status": "refused_or_unverified"}))
        return 1
    finally:
        if lock is not None:
            release_lock(lock)


if __name__ == "__main__":
    raise SystemExit(main())
