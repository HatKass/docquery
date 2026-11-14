#!/bin/sh
# Writes deploy/production/.env for a trial of the production stack on this machine (CI uses it too):
# https://localhost:8443 (TRIAL_HTTPS_PORT) with Caddy's own CA, the stub chat model (no API key, no
# cost), two api-service replicas, fixed demo passwords (demo123) and generous quotas, random
# infrastructure secrets.
#   sh deploy/production/configure-local-trial.sh
#   docker compose -f deploy/production/compose.yaml down -v     # if a trial ran before: new secrets
#   docker compose -f deploy/production/compose.yaml up -d --build --wait --wait-timeout 900
# Overwrites an existing .env: never run it on a real server.
set -eu
dir=$(dirname "$0")
https_port="${TRIAL_HTTPS_PORT:-8443}"
{
  sed \
    -e 's/^DOCQUERY_DOMAIN=.*/DOCQUERY_DOMAIN=localhost/' \
    -e 's/^CHAT_PROVIDER=.*/CHAT_PROVIDER=stub/' \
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
} > "$dir/.env.trial.tmp"
# Overwrite in place (no rename), then fill in the secrets.
cat "$dir/.env.trial.tmp" > "$dir/.env"
rm -f "$dir/.env.trial.tmp"
sh "$dir/generate-secrets.sh" "$dir/.env"
