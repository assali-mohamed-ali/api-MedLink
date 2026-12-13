#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
temp_dir="$(mktemp -d)"
trap 'rm -rf "$temp_dir"' EXIT

awk '
  /- name: Read the secrets from Vault/ { step = 1; next }
  step && /^    - name:/ { exit }
  step && /^      run: \|/ { body = 1; next }
  body { sub(/^        /, ""); print }
' .github/actions/deploy-compose/action.yml > "$temp_dir/read-vault"
test -s "$temp_dir/read-vault"

cat > "$temp_dir/curl" <<'MOCK'
#!/usr/bin/env bash
case "${!#}" in
  */oidc*) printf '{"value":"synthetic-jwt"}\n' ;;
  */login)
    case "$TEST_CASE" in
      forbidden) exit 22 ;;
      outage) exit 7 ;;
      invalid-login) printf '{"auth":{"client_token":42}}\n' ;;
      *) printf '{"auth":{"client_token":"synthetic-token"}}\n' ;;
    esac ;;
  */data/*)
    case "$TEST_CASE" in
      missing) printf '{"data":{}}\n' ;;
      malformed) printf '{invalid json\n' ;;
      revoked) exit 22 ;;
    esac ;;
  */revoke-self) touch "$RUNNER_TEMP/revoke-attempted" ;;
  *) exit 90 ;;
esac
MOCK
chmod +x "$temp_dir/curl"
export PATH="$temp_dir:$PATH"
export RUNNER_TEMP="$temp_dir" VAULT_ADDR=https://vault.invalid VAULT_ROLE=test VAULT_SECRET_PATH=test
export ACTIONS_ID_TOKEN_REQUEST_URL='https://github.invalid/oidc?test=1' ACTIONS_ID_TOKEN_REQUEST_TOKEN=synthetic
export DEPLOY_SETTINGS_FILE=unused DEPLOY_IMAGE=unused

for TEST_CASE in forbidden outage invalid-login missing malformed revoked; do
  export TEST_CASE
  if bash "$temp_dir/read-vault" > "$temp_dir/result" 2>&1; then
    echo "Vault failure unexpectedly allowed deployment: $TEST_CASE" >&2
    exit 1
  fi
  grep -q 'Deployment stopped before contacting the server' "$temp_dir/result"
  test ! -e "$temp_dir/secrets.json"
  test ! -e "$temp_dir/deploy.env"
  test ! -e "$temp_dir/backup.env"
done
test -f "$temp_dir/revoke-attempted"
echo 'Six Vault failure cases stopped before deployment'
