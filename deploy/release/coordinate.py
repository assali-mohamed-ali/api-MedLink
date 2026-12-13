#!/usr/bin/env python3
"""Coordinate a verified, locked, paired staging rollout with readback and rollback.

The plan is operator-controlled JSON. Each component has ``deploy``, ``read`` and
optional ``rollback`` argv lists. ``{image}`` is replaced inside each argument;
there is no shell evaluation. Put the lock and state on storage shared by every
release runner, so two operators cannot roll out different pairs at once.
"""

import argparse
import contextlib
import fcntl
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
IMMUTABLE = re.compile(
    r"ghcr\.io/assali-mohamed-ali/(?:api-medlink|medlink-dashboard)@sha256:[0-9a-f]{64}"
)
ORDER = ("api", "dashboard")


class RolloutError(Exception):
    pass


def read_plan(path):
    try:
        plan = json.loads(Path(path).read_text(), object_pairs_hook=_unique_keys)
    except (OSError, ValueError) as error:
        raise RolloutError(f"unreadable rollout plan: {error}") from error
    if not isinstance(plan, dict) or set(plan) != set(ORDER):
        raise RolloutError("the plan must describe exactly api and dashboard")
    for component in ORDER:
        steps = plan[component]
        if not isinstance(steps, dict) or not {"deploy", "read"} <= set(steps):
            raise RolloutError(f"{component} needs deploy and read argv lists")
        if set(steps) - {"deploy", "read", "rollback"}:
            raise RolloutError(f"{component} has an unknown step")
        for step, argv in steps.items():
            if (not isinstance(argv, list) or not argv
                    or not all(isinstance(word, str) and word for word in argv)):
                raise RolloutError(f"{component}.{step} must be a non-empty argv list")
    return plan


def _unique_keys(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate field {key}")
        result[key] = value
    return result


def _run(argv):
    return subprocess.run(argv, check=True, text=True, capture_output=True).stdout.strip()


def _immutable(value, component):
    expected = "api-medlink" if component == "api" else "medlink-dashboard"
    if not isinstance(value, str) or not IMMUTABLE.fullmatch(value) or f"/{expected}@" not in value:
        raise RolloutError(f"{component} readback is not the expected immutable image")
    return value


def _argv(plan, component, step, image):
    if step not in plan[component]:
        raise RolloutError(f"{component} has no {step} command")
    return [word.replace("{image}", image) for word in plan[component][step]]


def read_running(run, plan, component):
    output = run(_argv(plan, component, "read", ""))
    lines = [line for line in output.splitlines() if line]
    if len(lines) != 1:
        raise RolloutError(f"{component} readback must be exactly one image reference")
    return _immutable(lines[0], component)


def apply_and_verify(run, plan, component, image, step="deploy"):
    run(_argv(plan, component, step, image))
    running = read_running(run, plan, component)
    if running != image:
        raise RolloutError(f"{component} is not running the requested image after {step}")
    return running


def deploy_and_verify(run, plan, component, image):
    return apply_and_verify(run, plan, component, image)


@contextlib.contextmanager
def exclusive_lock(path):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a+") as handle:
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as error:
            raise RolloutError("another staging rollout holds the shared lock") from error
        try:
            yield
        finally:
            fcntl.flock(handle, fcntl.LOCK_UN)


def write_state(path, state):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    descriptor, temporary = tempfile.mkstemp(prefix=".medlink-rollout-", dir=path.parent)
    try:
        with os.fdopen(descriptor, "w") as handle:
            json.dump(state, handle, sort_keys=True, indent=2)
            handle.write("\n")
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(temporary, path)
    finally:
        with contextlib.suppress(FileNotFoundError):
            os.unlink(temporary)


def coordinate(manifest, evidence, bundle, trusted_key, lock, state_path, plan_path,
               verify, run=_run):
    plan = read_plan(plan_path)
    raw = Path(manifest).read_bytes()
    manifest_id = hashlib.sha256(raw).hexdigest()
    targets = {
        component: _immutable(data["image"], component)
        for component, data in _read_manifest(raw).items()
    }

    with exclusive_lock(lock):
        # Verification is repeated under the rollout lock: a valid signed pair that
        # changed on disk between check and use must never be deployed.
        verify(manifest, evidence, bundle, trusted_key)
        previous = {}
        for component in ORDER:
            previous[component] = read_running(run, plan, component)
        state = {
            "schema": 1, "manifestSha256": manifest_id, "status": "in_progress",
            "components": {
                component: {"previous": previous[component], "target": targets[component]}
                for component in ORDER
            },
        }
        write_state(state_path, state)
        attempted = []
        try:
            for component in ORDER:
                attempted.append(component)
                deploy_and_verify(run, plan, component, targets[component])
        except Exception as error:
            recovery = []
            failed = []
            for component in reversed(attempted):
                if previous[component] == targets[component]:
                    continue
                try:
                    step = "rollback" if "rollback" in plan[component] else "deploy"
                    apply_and_verify(run, plan, component, previous[component], step)
                    recovery.append(f"rolled back {component}")
                except Exception as rollback_error:  # noqa: BLE001 - keep recovering the rest
                    failed.append(component)
                    recovery.append(f"{component} rollback failed: {rollback_error}")
            state["status"] = "manual_recovery" if failed else "rolled_back"
            state["recovery"] = recovery
            write_state(state_path, state)
            raise RolloutError(
                f"rollout failed ({error}); recovery: {'; '.join(recovery) or 'none needed'}"
            ) from error
        state["status"] = "succeeded"
        state["components"] = {
            component: {**state["components"][component], "running": targets[component]}
            for component in ORDER
        }
        write_state(state_path, state)
        return manifest_id


def _read_manifest(raw):
    try:
        manifest = json.loads(raw)
    except ValueError as error:
        raise RolloutError(f"invalid manifest: {error}") from error
    if not isinstance(manifest, dict):
        raise RolloutError("invalid manifest")
    try:
        return {component: manifest[component] for component in ORDER}
    except (KeyError, TypeError) as error:
        raise RolloutError("manifest needs both component objects") from error


def verify_with_script(manifest, evidence, bundle, trusted_key):
    subprocess.run([
        sys.executable, str(HERE / "verify-pair.py"), str(manifest),
        "--evidence", str(evidence), "--bundle", str(bundle),
        "--trusted-key", str(trusted_key),
    ], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest")
    parser.add_argument("--evidence", required=True)
    parser.add_argument("--bundle", required=True)
    parser.add_argument("--trusted-key", required=True)
    parser.add_argument("--plan", required=True)
    parser.add_argument("--lock", required=True, help="lock file on shared storage")
    parser.add_argument("--state", required=True, help="state file on shared storage")
    args = parser.parse_args()
    try:
        identifier = coordinate(
            args.manifest, args.evidence, args.bundle, args.trusted_key,
            args.lock, args.state, args.plan, verify_with_script,
        )
    except (RolloutError, subprocess.CalledProcessError) as error:
        print(f"Rollout rejected: {error}", file=sys.stderr)
        return 1
    print("rolled out staging release manifest " + identifier)
    return 0


if __name__ == "__main__":
    sys.exit(main())
