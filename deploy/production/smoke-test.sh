#!/bin/sh
# Checks the public surface of a running deployment: what must be reachable is, what must not be
# (metrics, other actuator endpoints, the Keycloak admin console) is not.
#   sh deploy/production/smoke-test.sh https://docquery.example.com
#   sh deploy/production/smoke-test.sh https://localhost        # local trial / CI (-k: Caddy's own CA)
set -eu
base="${1:?usage: smoke-test.sh <public URL>}"
failures=0

status() { curl -k -s -o /dev/null -w '%{http_code}' --max-time 15 "$base$1"; }

expect() {
  actual=$(status "$2")
  if [ "$actual" = "$1" ]; then
    echo "ok    $1  $2"
  else
    echo "FAIL  expected $1, got $actual  $2"
    failures=$((failures + 1))
  fi
}

expect 200 /
expect 200 /workspaces/some-client-side-route
expect 200 /config.json
expect 200 /actuator/health
expect 200 /actuator/health/readiness
expect 404 /actuator/prometheus
expect 404 /actuator/env
expect 404 /actuator
expect 401 /api/me
expect 200 /keycloak/realms/docquery/.well-known/openid-configuration
expect 404 /keycloak/admin/
expect 404 /keycloak/admin/master/console/
expect 404 /keycloak/realms/master/../../admin/

issuer=$(curl -k -s --max-time 15 "$base/keycloak/realms/docquery/.well-known/openid-configuration" | sed -n 's/.*"issuer":"\([^"]*\)".*/\1/p')
if [ "$issuer" = "$base/keycloak/realms/docquery" ]; then
  echo "ok    issuer $issuer"
else
  echo "FAIL  issuer is '$issuer', expected $base/keycloak/realms/docquery"
  failures=$((failures + 1))
fi
if curl -k -s --max-time 15 "$base/actuator/health" | grep -q '"components"'; then
  echo "FAIL  /actuator/health shows component details"
  failures=$((failures + 1))
fi

[ "$failures" -eq 0 ] && echo "All checks passed." || { echo "$failures check(s) failed."; exit 1; }
