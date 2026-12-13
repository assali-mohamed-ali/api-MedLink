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
if [[ "${*: -2}" == 'config --quiet' ]]; then
  [[ "${INVALID_CONFIGURATION:-0}" == 0 ]]
elif [[ "$*" == *'ps -q app' ]]; then
  printf '%s\n' fixture-container
elif [[ "$*" == *'container inspect'* ]]; then
  cat "$TEST_STATE"
elif [[ "$*" == *'image inspect'* ]]; then
  if [[ "$*" == *"$TEST_PREVIOUS_IMAGE"* ]]; then
    printf '%s\n' "$TEST_PREVIOUS_DIGEST"
  else
    printf '%s\n' "$TEST_DIGEST"
  fi
elif [[ "$*" == *'up -d --no-build --remove-orphans app' ]]; then
  ! flock -n "$TEST_PROJECT/.medlink-config.lock" true
  if [[ ! -e "$TEST_UP_MARKER" ]]; then
    touch "$TEST_UP_MARKER"
    printf '%s %s\n' "$TEST_IMAGE" "$TEST_DIGEST" > "$TEST_STATE"
  else
    printf '%s %s\n' "$TEST_PREVIOUS_IMAGE" "$TEST_PREVIOUS_DIGEST" > "$TEST_STATE"
  fi
fi
DOCKER
cat >"$work/bin/mv" <<'MOVE'
#!/usr/bin/env bash
if [[ "${INTERRUPT_ACTIVATION:-0}" == 1 && "${*: -1}" == */docker-compose.server.yml && ! -e "$FAILED_MOVE" ]]; then
    touch "$FAILED_MOVE"
    exit 1
fi
exec "$REAL_MOVE" "$@"
MOVE
cat >"$work/bin/curl" <<'CURL'
#!/usr/bin/env bash
if flock -n "$TEST_PROJECT/.medlink-config.lock" true; then exit 17; fi
if [[ "${FAIL_ROLLBACK:-0}" == 1 ]]; then exit 22; fi
if [[ "${FAIL_READINESS:-0}" == 1 ]] && grep -qF "$TEST_IMAGE" "$TEST_STATE"; then exit 22; fi
printf '%s\n' '{"status":"UP"}'
CURL
cat >"$work/bin/sleep" <<'MOCK_SLEEP'
#!/usr/bin/env bash
exit 0
MOCK_SLEEP
chmod +x "$work/bin/"*
export TEST_PROJECT="$project"
export TEST_STATE="$work/running-image"
export TEST_UP_MARKER="$work/up-started"
export TEST_DIGEST="sha256:$(printf '%064d' 0)"
export TEST_IMAGE="ghcr.io/assali-mohamed-ali/api-medlink@$TEST_DIGEST"
export TEST_PREVIOUS_DIGEST="sha256:$(printf '%064d' 1)"
export TEST_PREVIOUS_IMAGE="ghcr.io/assali-mohamed-ali/api-medlink@$TEST_PREVIOUS_DIGEST"
printf '%s %s\n' "$TEST_PREVIOUS_IMAGE" "$TEST_PREVIOUS_DIGEST" > "$TEST_STATE"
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

populate
rm -f "$TEST_UP_MARKER"
printf '%s %s\n' "$TEST_PREVIOUS_IMAGE" "$TEST_PREVIOUS_DIGEST" > "$TEST_STATE"
if FAIL_READINESS=1 bash deploy/install-compose-config.sh "$project" "$candidate" "$TEST_IMAGE" \
    https://staging.example.test/readyz >"$work/result" 2>&1; then
  echo 'Failed readiness was reported as successful' >&2
  exit 1
fi
grep -q 'previous API image was restored' "$work/result"
grep -qF "$TEST_PREVIOUS_IMAGE" "$TEST_STATE"
assert_live
populate
rm -f "$TEST_UP_MARKER"
printf '%s %s\n' "$TEST_PREVIOUS_IMAGE" "$TEST_PREVIOUS_DIGEST" > "$TEST_STATE"
if FAIL_READINESS=1 FAIL_ROLLBACK=1 bash deploy/install-compose-config.sh "$project" "$candidate" "$TEST_IMAGE" \
    https://staging.example.test/readyz >"$work/result" 2>&1; then
  echo 'Failed readiness and rollback were reported as successful' >&2
  exit 1
fi
grep -q 'automatic rollback did not complete' "$work/result"
assert_live
populate
rm -f "$TEST_UP_MARKER"
printf '%s %s\n' "$TEST_PREVIOUS_IMAGE" "$TEST_PREVIOUS_DIGEST" > "$TEST_STATE"
bash deploy/install-compose-config.sh "$project" "$candidate" "$TEST_IMAGE" \
  https://staging.example.test/readyz >"$work/result"
grep -q 'Previous deployment configuration retained' "$work/result"
grep -qF "$TEST_IMAGE" "$TEST_STATE"
test "$(find "$project" -maxdepth 1 -type d -name '.medlink-rollback.*' | wc -l)" -le 5
echo 'PASS lock during rollout and readiness, configuration restore, failed-rollout rollback, and bounded snapshots'
