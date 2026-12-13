#!/usr/bin/env python3
"""Verify an operator-signed staging release record and both immutable artifacts."""

import argparse
import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path

REPOSITORIES = {
    "api": ("api-MedLink", "api-medlink", "cd.yml"),
    "dashboard": ("medlink-dashboard", "medlink-dashboard", "container-security.yml"),
}
OWNER = "assali-mohamed-ali"
ISSUER = "https://token.actions.githubusercontent.com"
ROLES = {"PATIENT", "PRACTITIONER", "ADMINISTRATIVE_STAFF"}
STORIES = {f"US-{number:02}" for number in range(1, 33)}


def unique_keys(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate manifest field {key}")
        result[key] = value
    return result


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def check_pair(manifest, evidence_hash, report):
    if manifest["schema"] != 1 or manifest["environment"] != "staging":
        raise ValueError("expected a v1 staging manifest")
    for component, (_, registry, _) in REPOSITORIES.items():
        artifact = manifest[component]
        if not re.fullmatch(r"[0-9a-f]{40}", artifact["commit"]):
            raise ValueError(f"invalid {component} commit")
        if not re.fullmatch(rf"ghcr\.io/{OWNER}/{registry}@sha256:[0-9a-f]{{64}}", artifact["image"]):
            raise ValueError(f"invalid immutable {component} image")
    if not re.fullmatch(r"[0-9]+(?:\.[0-9]+)*", manifest["databaseMigration"]):
        raise ValueError("invalid Flyway version")
    if not re.fullmatch(r"[0-9a-f]{64}", manifest["identityContractSha256"]):
        raise ValueError("invalid Keycloak contract hash")

    acceptance = manifest["acceptance"]
    if (acceptance["outcome"] != "passed" or acceptance["runner"] != "real-chromium"
            or acceptance["evidenceSha256"] != evidence_hash
            or set(acceptance["roles"]) != ROLES or set(acceptance["stories"]) != STORIES):
        raise ValueError("complete real-browser staging evidence is required")
    if report["environment"] != "staging":
        raise ValueError("acceptance must come from the deployed staging environment")
    for field in ("runner", "outcome", "api", "dashboard", "databaseMigration",
                  "identityContractSha256", "roles", "stories"):
        if report[field] != acceptance[field]:
            raise ValueError(f"acceptance report {field} differs from the signed release record")
    for component in REPOSITORIES:
        if acceptance[component] != manifest[component]:
            raise ValueError(f"{component} acceptance pair mismatch")
    if (acceptance["databaseMigration"] != manifest["databaseMigration"]
            or acceptance["identityContractSha256"] != manifest["identityContractSha256"]):
        raise ValueError("acceptance schema or realm mismatch")


def verify_artifacts(manifest):
    for component, (repository, _, workflow) in REPOSITORIES.items():
        repo = f"{OWNER}/{repository}"
        signer = f"{repo}/.github/workflows/{workflow}"
        artifact = manifest[component]
        subprocess.run([
            "cosign", "verify", "--certificate-identity", f"https://github.com/{signer}@refs/heads/staging",
            "--certificate-oidc-issuer", ISSUER, artifact["image"],
        ], check=True, stdout=subprocess.DEVNULL)
        subprocess.run([
            "gh", "attestation", "verify", f"oci://{artifact['image']}", "--repo", repo,
            "--signer-workflow", signer, "--source-ref", "refs/heads/staging", "--source-digest", artifact["commit"],
            "--predicate-type", "https://slsa.dev/provenance/v1",
        ], check=True, stdout=subprocess.DEVNULL)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--evidence", required=True, type=Path)
    parser.add_argument("--bundle", required=True, type=Path)
    parser.add_argument("--trusted-key", required=True, type=Path)
    args = parser.parse_args()
    try:
        # Use one private snapshot for both parsing and cryptographic verification.
        from tempfile import TemporaryDirectory

        with TemporaryDirectory(prefix="medlink-pair-") as directory:
            snapshot = Path(directory) / "release.json"
            raw = args.manifest.read_bytes()
            snapshot.write_bytes(raw)
            manifest = json.loads(raw, object_pairs_hook=unique_keys)
            evidence = args.evidence.read_bytes()
            check_pair(manifest, sha256(evidence), json.loads(evidence, object_pairs_hook=unique_keys))
            subprocess.run([
                "cosign", "verify-blob", "--key", str(args.trusted_key), "--bundle", str(args.bundle), str(snapshot),
            ], check=True, stdout=subprocess.DEVNULL)
        verify_artifacts(manifest)
        print("verified staging release manifest " + sha256(raw))
    except (OSError, TypeError, KeyError, ValueError, subprocess.CalledProcessError) as error:
        print(f"Release pair rejected ({type(error).__name__})", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
