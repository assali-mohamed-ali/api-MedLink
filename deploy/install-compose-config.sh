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
restore_interrupted() {
  local failure=$?
  trap - EXIT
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
      echo 'Rollout failed. Verify the running image, database credentials and schema before recovery.' >&2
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
  compose up -d --no-build --remove-orphans app
  running_container="$(compose ps -q app)"
  test -n "$running_container"
  read -r reference actual < <(docker container inspect --format '{{.Config.Image}} {{.Image}}' "$running_container")
  test "$reference" = "$image"
  test "$actual" = "$(docker image inspect --format '{{.Id}}' "$image")"
  ready=false
  for attempt in $(seq 1 30); do
    if body="$(curl -fsS --max-time 5 "$health_url")" && python3 -c 'import json, sys; sys.exit(json.load(sys.stdin).get("status") != "UP")' <<<"$body"; then
      ready=true
      break
    fi
    sleep 5
  done
  test "$ready" = true
fi

trap - EXIT INT TERM
echo "Previous deployment configuration retained at $backup"
prune_snapshots
