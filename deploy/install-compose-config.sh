#!/usr/bin/env bash
# Activate and optionally roll out a previously uploaded candidate under the host lock.
set -euo pipefail
umask 077

if (( $# != 2 && $# != 4 )); then
  echo 'Usage: install-compose-config.sh PROJECT CANDIDATE [IMAGE HEALTH_URL]' >&2
  exit 2
fi
image="${3:-}"
health_url="${4:-}"
if (( $# == 4 )) && [[ ! "$image" =~ ^ghcr\.io/assali-mohamed-ali/api-medlink@sha256:[0-9a-f]{64}$ || "$health_url" != https://* ]]; then
  echo 'Expected an immutable API image and HTTPS readiness URL' >&2
  exit 2
fi

project="$(realpath -e -- "$1")"
candidate="$(realpath -e -- "$2")"
case "$candidate" in
  "$project"/.medlink-candidate.*) ;;
  *) echo 'Candidate directory is outside the deployment project' >&2; exit 1 ;;
esac

files=(
  docker-compose.yml docker-compose.server.yml .env .backup.env
  docker/postgres/initdb/10-app-role.sh scripts/db-backup.sh scripts/db-restore.sh
  keycloak/realm-medlink.json monitoring/prometheus/prometheus.yml monitoring/alerts/alert-rules.yml
)
for file in "${files[@]}"; do
  test -f "$candidate/$file" && test ! -L "$candidate/$file" || {
    echo "Candidate is missing a regular deployment file: $file" >&2
    exit 1
  }
done
chmod 600 "$candidate/.env" "$candidate/.backup.env"
docker compose --project-directory "$candidate" --env-file "$candidate/.env"   -f "$candidate/docker-compose.yml" -f "$candidate/docker-compose.server.yml" config --quiet

exec 9>"$project/.medlink-config.lock"
flock -n 9 || { echo 'Another configuration activation is running' >&2; exit 1; }
compose() {
  docker compose --project-directory "$project" --env-file "$project/.env" \
    -f "$project/docker-compose.yml" -f "$project/docker-compose.server.yml" "$@"
}
backup="$(mktemp -d "$project/.medlink-rollback.XXXXXXXX")"
for file in "${files[@]}"; do
  if [[ -e "$project/$file" ]]; then
    test -f "$project/$file" && test ! -L "$project/$file"
    mkdir -p "$backup/$(dirname "$file")"
    cp -p "$project/$file" "$backup/$file"
  fi
done

if [[ -n "$image" && -f "$backup/.env" ]]; then
  previous_container="$(compose ps -q app)"
  if [[ -n "$previous_container" ]]; then
    docker container inspect --format '{{.Config.Image}} {{.Image}}' "$previous_container" >"$backup/api-image"
  fi
fi

prune_snapshots() {
  local count=0 entry previous
  while IFS= read -r -d '' entry; do
    previous="${entry#* }"
    [[ "${previous##*/}" =~ ^\.medlink-rollback\.[[:alnum:]]{8}$ ]] || continue
    count=$((count + 1))
    if (( count > 5 )); then
      rm -rf -- "$previous" || echo "Could not remove an old rollback snapshot" >&2
    fi
  done < <(find "$project" -maxdepth 1 -type d -name '.medlink-rollback.*' -printf '%T@ %p\0' | sort -zrn)
}

changed=()
rollout_started=0
wait_ready() {
  local attempt body
  for attempt in $(seq 1 30); do
    if body="$(curl -fsS --max-time 5 "$health_url")" && python3 -c 'import json, sys; sys.exit(json.load(sys.stdin).get("status") != "UP")' <<<"$body"; then
      return 0
    fi
    sleep 5
  done
  return 1
}
rollback_rollout() {
  local reference actual
  test -f "$backup/api-image" || {
    echo 'Rollout failed before a previous API image could be recorded; no automatic rollback.' >&2
    return 1
  }
  read -r reference actual < "$backup/api-image" || return 1
  if [[ ! "$reference" =~ ^ghcr\.io/assali-mohamed-ali/api-medlink@sha256:[0-9a-f]{64}$ ]]; then
    echo 'Previous API image is not digest-pinned; automatic rollback refused.' >&2
    return 1
  fi
  if ! compose up -d --no-build --remove-orphans app >&2; then
    echo 'Rollback could not recreate the previous API container.' >&2
    return 1
  fi
  local container
  container="$(compose ps -q app)"
  if [[ -z "$container" ]]; then
    echo 'Rollback left no running API container.' >&2
    return 1
  fi
  read -r current_ref current_id < <(docker container inspect --format '{{.Config.Image}} {{.Image}}' "$container")
  if [[ "$current_ref" != "$reference" || "$current_id" != "$actual" ]]; then
    echo 'Rollback readback did not find the previous API image.' >&2
    return 1
  fi
  if ! wait_ready; then
    echo 'Previous API image restarted but did not become ready.' >&2
    return 1
  fi
  echo "Rolled back to the previous API image: $reference" >&2
  return 0
}
restore_interrupted() {
  local failure=$?
  trap - EXIT INT TERM
  if (( failure != 0 )); then
    for file in "${changed[@]}"; do
      if [[ -f "$backup/$file" ]]; then
        cp -p "$backup/$file" "$candidate/$file" && mv -f "$candidate/$file" "$project/$file" ||
          echo "Restore failed for deployment file: $file" >&2
      else
        rm -f "$project/$file"
      fi
    done
    prune_snapshots
    echo "Deployment configuration snapshot retained at $backup" >&2
    if [[ -n "$image" ]]; then
      if (( rollout_started == 1 )); then
        if rollback_rollout; then
          echo 'Rollout failed; the previous API image was restored. Database and Keycloak compatibility still need operator review.' >&2
        else
          echo 'Rollout failed and automatic rollback did not complete. Verify the running image, database credentials and schema before recovery.' >&2
        fi
      else
        echo 'Deployment stopped before the API rollout; no container change was made.' >&2
      fi
    fi
  fi
  exit "$failure"
}
trap restore_interrupted EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
for file in "${files[@]}"; do
  mkdir -p "$project/$(dirname "$file")"
  changed+=("$file")
  mv -f "$candidate/$file" "$project/$file"
done
if [[ -n "$image" ]]; then
  compose up -d --wait --wait-timeout 120 postgres
  # Read the activated file even when PostgreSQL retains an older bind mount.
  compose exec -T postgres bash -s < "$project/docker/postgres/initdb/10-app-role.sh"
  rollout_started=1
  compose up -d --no-build --remove-orphans app
  running_container="$(compose ps -q app)"
  test -n "$running_container"
  read -r reference actual < <(docker container inspect --format '{{.Config.Image}} {{.Image}}' "$running_container")
  test "$reference" = "$image"
  test "$actual" = "$(docker image inspect --format '{{.Id}}' "$image")"
  wait_ready
fi

trap - EXIT INT TERM
echo "Previous deployment configuration retained at $backup"
prune_snapshots
