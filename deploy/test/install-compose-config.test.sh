#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
project="$work/project"
candidate="$project/.medlink-candidate.test"
mkdir -p "$candidate" "$work/bin"
export PATH="$work/bin:$PATH"
export REAL_MOVE="$(command -v mv)"
cat >"$work/bin/docker" <<'DOCKER'
#!/usr/bin/env bash
[[ "${*: -2}" == 'config --quiet' && "${INVALID_CONFIGURATION:-0}" == 0 ]]
DOCKER
cat >"$work/bin/mv" <<'MOVE'
#!/usr/bin/env bash
if [[ "${INTERRUPT_ACTIVATION:-0}" == 1 && "${*: -1}" == */docker-compose.server.yml && ! -e "$FAILED_MOVE" ]]; then
    touch "$FAILED_MOVE"
    exit 1
fi
exec "$REAL_MOVE" "$@"
MOVE
chmod +x "$work/bin/"*
files=(
  docker-compose.yml docker-compose.server.yml .env .backup.env
  docker/postgres/initdb/10-app-role.sh scripts/db-backup.sh scripts/db-restore.sh
  keycloak/realm-medlink.json monitoring/prometheus/prometheus.yml monitoring/alerts/alert-rules.yml
)
populate() {
  for file in "${files[@]}"; do
    mkdir -p "$project/$(dirname "$file")" "$candidate/$(dirname "$file")"
    printf 'live\n' >"$project/$file"
    printf 'candidate\n' >"$candidate/$file"
  done
  chmod +x "$candidate/docker/postgres/initdb/10-app-role.sh"
}
assert_live() {
  for file in "${files[@]}"; do grep -qx live "$project/$file"; done
}
populate
if INVALID_CONFIGURATION=1 bash deploy/install-compose-config.sh "$project" "$candidate" >"$work/result" 2>&1; then
  echo 'Invalid Compose configuration was accepted' >&2
  exit 1
fi
assert_live
if INTERRUPT_ACTIVATION=1 FAILED_MOVE="$work/failed-move" bash deploy/install-compose-config.sh "$project" "$candidate" >"$work/result" 2>&1; then
  echo 'Interrupted activation was reported as successful' >&2
  exit 1
fi
assert_live

populate
bash deploy/install-compose-config.sh "$project" "$candidate" >"$work/result"
snapshot="$(sed -n 's/^Previous deployment configuration retained at //p' "$work/result")"
test "$(stat -c '%a' "$snapshot")" = 700
test "$(stat -c '%a' "$project/.env")" = 600
test -x "$project/docker/postgres/initdb/10-app-role.sh"
for file in "${files[@]}"; do
  grep -qx candidate "$project/$file"
  grep -qx live "$snapshot/$file"
done
echo 'PASS invalid configuration refusal, interrupted file replacement restoration, and successful activation'
