#!/usr/bin/env bash
# Activate a previously uploaded candidate. Keep the last live configuration private on the host.
set -euo pipefail
umask 077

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
backup="$(mktemp -d "$project/.medlink-rollback.XXXXXXXX")"
for file in "${files[@]}"; do
  if [[ -e "$project/$file" ]]; then
    test -f "$project/$file" && test ! -L "$project/$file"
    mkdir -p "$backup/$(dirname "$file")"
    cp -p "$project/$file" "$backup/$file"
  fi
done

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
    echo "Deployment configuration snapshot retained at $backup" >&2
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
trap - EXIT INT TERM
echo "Previous deployment configuration retained at $backup"
