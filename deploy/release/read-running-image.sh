#!/usr/bin/env bash
# Read the immutable image reference and verify that its local image ID is running.
set -euo pipefail
if [[ $# != 1 || ! "$1" =~ ^[0-9a-f]{12,64}$ ]]; then
  echo 'Supply one Compose container ID.' >&2
  exit 2
fi
read -r running reference actual < <(
  docker container inspect --format '{{.State.Running}} {{.Config.Image}} {{.Image}}' "$1"
)
if [[ "$running" != true || ! "$reference" =~ ^ghcr\.io/assali-mohamed-ali/(api-medlink|medlink-dashboard)@sha256:[0-9a-f]{64}$ ]]; then
  echo 'Expected a running MedLink container with an immutable image reference.' >&2
  exit 1
fi
expected="$(docker image inspect --format '{{.Id}}' "$reference")"
if [[ "$actual" != "$expected" || ! "$actual" =~ ^sha256:[0-9a-f]{64}$ ]]; then
  echo 'Running image ID does not match the requested digest.' >&2
  exit 1
fi
printf '%s\n' "$reference"
