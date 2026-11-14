#!/bin/sh
# Configures deploy/production/.env for a trial of the production stack on this machine (CI uses it too):
# https://localhost:8443 (TRIAL_HTTPS_PORT) with Caddy's own CA, two api-service replicas, fixed demo
# passwords (demo123), generous quotas, random infrastructure secrets, and a chat model of your choice.
#
#   sh deploy/production/configure-local-trial.sh [--chat stub|ollama|anthropic] [--force]
#
#   --chat stub       default; CI. No AI model: answers are simulated (the chat shows a test-mode banner).
#   --chat ollama     the Ollama installed natively on this machine answers (TRIAL_OLLAMA_URL, default
#                     http://host.docker.internal:11434; model TRIAL_OLLAMA_CHAT_MODEL, default llama3.2:3b,
#                     pull it there first). Embeddings stay in the stack's own Ollama container.
#   --chat anthropic  Claude (paid, under the daily spending cap). Needs ANTHROPIC_API_KEY in the
#                     environment or in the repository's .env.
#   --force           write a new .env even though one exists (new secrets: see below).
#
# No .env yet: writes a complete one. A .env exists: without --force only the chat settings are changed
# (with --chat), everything else - secrets, passwords, ports - is kept. That matters: Postgres and
# Keycloak store their passwords in their volumes on first start, so a .env with new secrets no longer
# matches them (Keycloak cannot reach its database). After --force, recreate the volumes:
#   docker compose -f deploy/production/compose.yaml down -v
# Then: docker compose -f deploy/production/compose.yaml up -d --build --wait --wait-timeout 900
# Never run this on a real server: it sets demo passwords.
set -eu
dir=$(dirname "$0")
env_file="$dir/.env"
repo_env="$dir/../../.env"
https_port="${TRIAL_HTTPS_PORT:-8443}"
chat=""
force=false

usage() { sed -n '6,12p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --chat) [ $# -ge 2 ] || usage; chat="$2"; shift 2 ;;
    --chat=*) chat="${1#--chat=}"; shift ;;
    --force) force=true; shift ;;
    -h|--help) usage ;;
    *) echo "Unknown option: $1" >&2; usage ;;
  esac
done
case "$chat" in
  ""|stub|ollama|anthropic) ;;
  *) echo "--chat must be stub, ollama or anthropic (got: $chat)" >&2; exit 2 ;;
esac

# set_var FILE NAME VALUE: replaces NAME=... or appends it. Rewrites the file in place (no rename:
# works where a rename of a file Docker has open is refused).
set_var() {
  tmp="$1.tmp.$$"
  found=false
  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in
      "$2="*) printf '%s=%s\n' "$2" "$3"; found=true ;;
      *) printf '%s\n' "$line" ;;
    esac
  done < "$1" > "$tmp"
  $found || printf '%s=%s\n' "$2" "$3" >> "$tmp"
  cat "$tmp" > "$1"
  rm -f "$tmp"
}

# The value of NAME in FILE (last assignment), empty if absent. Never printed.
value_in() { [ -f "$2" ] && sed -n "s/^$1=//p" "$2" | tail -n 1 | tr -d '\r"' || true; }

configure_chat() {
  case "$1" in
    stub)
      set_var "$env_file" CHAT_PROVIDER stub
      set_var "$env_file" OLLAMA_CHAT_BASE_URL "" ;;
    ollama)
      url="${TRIAL_OLLAMA_URL:-http://host.docker.internal:11434}"
      model="${TRIAL_OLLAMA_CHAT_MODEL:-llama3.2:3b}"
      set_var "$env_file" CHAT_PROVIDER ollama
      set_var "$env_file" OLLAMA_CHAT_BASE_URL "$url"
      set_var "$env_file" OLLAMA_CHAT_MODEL "$model"
      # Best effort: the native Ollama is localhost from here, host.docker.internal from the containers.
      if command -v curl >/dev/null 2>&1; then
        local_url=$(printf '%s' "$url" | sed 's#host\.docker\.internal#localhost#')
        if ! tags=$(curl -fsS --max-time 5 "$local_url/api/tags" 2>/dev/null); then
          echo "Warning: no Ollama answers at $local_url. Start it before the stack (ollama serve)." >&2
        elif ! printf '%s' "$tags" | grep -q "\"$model\""; then
          echo "Warning: $model is not in that Ollama yet: ollama pull $model" >&2
        fi
      fi ;;
    anthropic)
      key="${ANTHROPIC_API_KEY:-$(value_in ANTHROPIC_API_KEY "$repo_env")}"
      [ -n "$key" ] || key=$(value_in ANTHROPIC_API_KEY "$env_file")
      if [ -z "$key" ]; then
        echo "--chat anthropic needs ANTHROPIC_API_KEY (environment or the repository's .env)." >&2
        exit 1
      fi
      set_var "$env_file" CHAT_PROVIDER anthropic
      set_var "$env_file" OLLAMA_CHAT_BASE_URL ""
      set_var "$env_file" ANTHROPIC_API_KEY "$key" ;;
  esac
}

if [ -f "$env_file" ] && ! $force; then
  if [ -z "$chat" ]; then
    echo "$env_file exists; not overwritten. Its secrets match the existing volumes." >&2
    echo "  Change only the chat model:  sh $0 --chat stub|ollama|anthropic" >&2
    echo "  Start over (new secrets):    sh $0 --force   then   docker compose -f $dir/compose.yaml down -v" >&2
    exit 1
  fi
  configure_chat "$chat"
  echo "Chat model set to $chat in $env_file; secrets, passwords and ports unchanged."
  echo "Apply it: docker compose -f $dir/compose.yaml up -d --wait   (recreates the api-service containers)"
  exit 0
fi

{
  sed \
    -e 's/^DOCQUERY_DOMAIN=.*/DOCQUERY_DOMAIN=localhost/' \
    -e 's/^API_REPLICAS=.*/API_REPLICAS=2/' \
    -e 's/^DEMO_OWNER_PASSWORD=.*/DEMO_OWNER_PASSWORD=demo123/' \
    -e 's/^ADMIN_PASSWORD=.*/ADMIN_PASSWORD=demo123/' \
    -e 's/^DEMO_ACCOUNTS_HINT=.*/DEMO_ACCOUNTS_HINT=owner, member, viewer, admin (password demo123)/' \
    -e 's/^QUOTA_MAX_WORKSPACES_PER_USER=.*/QUOTA_MAX_WORKSPACES_PER_USER=5/' \
    -e 's/^QUOTA_DAILY_QUESTIONS_PER_USER=.*/QUOTA_DAILY_QUESTIONS_PER_USER=500/' \
    -e 's/^QUOTA_DAILY_UPLOADS_PER_USER=.*/QUOTA_DAILY_UPLOADS_PER_USER=100/' \
    -e 's/^QUOTA_MAX_DOCUMENTS_PER_WORKSPACE=.*/QUOTA_MAX_DOCUMENTS_PER_WORKSPACE=100/' \
    -e "s/^POSTGRES_PORT=.*/POSTGRES_PORT=${TRIAL_POSTGRES_PORT:-55433}/" \
    -e "s/^KEYCLOAK_ADMIN_PORT=.*/KEYCLOAK_ADMIN_PORT=${TRIAL_KEYCLOAK_ADMIN_PORT:-18180}/" \
    -e "s/^GRAFANA_PORT=.*/GRAFANA_PORT=${TRIAL_GRAFANA_PORT:-13000}/" \
    "$dir/env.example"
  printf '\n# Local trial: published ports and the resulting public URL.\n'
  printf 'HTTPS_PORT=%s\nHTTP_PORT=%s\nDOCQUERY_PUBLIC_URL=https://localhost:%s\n' \
    "$https_port" "${TRIAL_HTTP_PORT:-8880}" "$https_port"
} > "$env_file.trial.tmp"
# Write in place (no rename), then the chat model and the secrets.
cat "$env_file.trial.tmp" > "$env_file"
rm -f "$env_file.trial.tmp"
configure_chat "${chat:-stub}"
sh "$dir/generate-secrets.sh" "$env_file"
echo "Chat model: ${chat:-stub}."
