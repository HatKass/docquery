#!/bin/sh
# Tests configure-local-trial.sh in a throwaway copy of the repository layout (CI runs it; so can you):
#   sh deploy/production/test-configure-local-trial.sh
# Never touches the real deploy/production/.env.
set -eu
src=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/repo/deploy/production"
cp "$src/configure-local-trial.sh" "$src/generate-secrets.sh" "$src/env.example" "$work/repo/deploy/production/"
dir="$work/repo/deploy/production"
env_file="$dir/.env"
# No Ollama check against a real local Ollama: an address nothing listens on.
export TRIAL_OLLAMA_URL="http://127.0.0.1:9"
unset ANTHROPIC_API_KEY 2>/dev/null || true
failures=0

configure() { sh "$dir/configure-local-trial.sh" "$@" >"$work/out" 2>&1; }
value() { sed -n "s/^$1=//p" "$env_file" | tail -n 1; }
checksum() { cksum < "$env_file"; }
check() {
  if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "FAIL  $1: expected '$3', got '$2'"; failures=$((failures + 1)); fi
}
status() { if "$@"; then echo 0; else echo $?; fi; }

check "fresh .env is written" "$(status configure)" 0
check "  stub by default" "$(value CHAT_PROVIDER)" stub
check "  no secret left unset" "$(grep -c '=CHANGE_ME$' "$env_file" || true)" 0
check "  trial URL" "$(value DOCQUERY_PUBLIC_URL)" https://localhost:8443
check "  exactly one CHAT_PROVIDER line" "$(grep -c '^CHAT_PROVIDER=' "$env_file")" 1
postgres_password=$(value POSTGRES_PASSWORD)
keycloak_password=$(value KEYCLOAK_DB_PASSWORD)

before=$(checksum)
check "existing .env without options is refused" "$(status configure)" 1
check "  and left untouched" "$(checksum)" "$before"
check "  the refusal explains why" "$(grep -c 'not overwritten' "$work/out")" 1

check "--chat ollama on an existing .env" "$(status configure --chat ollama)" 0
check "  provider" "$(value CHAT_PROVIDER)" ollama
check "  native Ollama URL" "$(value OLLAMA_CHAT_BASE_URL)" http://127.0.0.1:9
check "  default model" "$(value OLLAMA_CHAT_MODEL)" llama3.2:3b
check "  Postgres password kept" "$(value POSTGRES_PASSWORD)" "$postgres_password"
check "  Keycloak DB password kept" "$(value KEYCLOAK_DB_PASSWORD)" "$keycloak_password"
check "  warns that no Ollama answers" "$(grep -c 'no Ollama answers' "$work/out")" 1

before=$(checksum)
check "--chat anthropic without a key is refused" "$(status configure --chat anthropic)" 1
check "  and leaves the .env untouched" "$(checksum)" "$before"

printf 'ANTHROPIC_API_KEY=sk-ant-test-0000\n' > "$work/repo/.env"
check "--chat anthropic with the key in the repository .env" "$(status configure --chat anthropic)" 0
check "  provider" "$(value CHAT_PROVIDER)" anthropic
check "  key copied" "$(value ANTHROPIC_API_KEY)" sk-ant-test-0000
check "  separate Ollama cleared" "$(value OLLAMA_CHAT_BASE_URL)" ""
check "  the key is never printed" "$(grep -c 'sk-ant' "$work/out" || true)" 0
check "  Postgres password still kept" "$(value POSTGRES_PASSWORD)" "$postgres_password"

check "--chat stub switches back" "$(status configure --chat stub)" 0
check "  provider" "$(value CHAT_PROVIDER)" stub

check "--force writes a new .env" "$(status configure --force --chat ollama)" 0
check "  provider" "$(value CHAT_PROVIDER)" ollama
if [ "$(value POSTGRES_PASSWORD)" = "$postgres_password" ]; then
  echo "FAIL  --force should generate new secrets"; failures=$((failures + 1))
else
  echo "ok      new secrets"
fi

check "unknown provider is rejected" "$(status configure --chat gpt)" 2
check "unknown option is rejected" "$(status configure --frobnicate)" 2

if [ "$failures" -gt 0 ]; then echo "$failures check(s) failed."; exit 1; fi
echo "All checks passed."
