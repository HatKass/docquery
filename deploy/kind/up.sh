#!/usr/bin/env bash
# Creates a local kind cluster, installs an ingress controller and the DocQuery chart, then runs the
# chart's smoke test. Needs: docker, kind, kubectl, helm. Run from the repository root:
#   ./deploy/kind/up.sh            # create + install (images: docker compose -f deploy/production/compose.yaml build)
#   ./deploy/kind/up.sh --upgrade  # re-install the chart only
#   kind delete cluster --name docquery
set -euo pipefail
cd "$(dirname "$0")/../.."

CLUSTER=docquery
NAMESPACE=docquery
TRAEFIK_CHART_VERSION="${TRAEFIK_CHART_VERSION:-42.3.2}"
# The application images are local builds; the node pulls the pinned third-party images itself
# ("kind load" fails for multi-platform images in Docker Desktop's containerd image store).
IMAGES=(docquery/api-service:local docquery/ingestion-worker:local docquery/frontend:local)

if [[ "${1:-}" != "--upgrade" ]]; then
  kind get clusters | grep -qx "$CLUSTER" || kind create cluster --config deploy/kind/kind-config.yaml
  # Ingress controller (Traefik), its web entrypoint on NodePort 30080 = http://localhost:8088.
  helm repo add traefik https://traefik.github.io/charts >/dev/null 2>&1 || true
  helm repo update traefik >/dev/null
  helm upgrade --install traefik traefik/traefik --version "$TRAEFIK_CHART_VERSION" \
    --namespace traefik --create-namespace \
    --set service.spec.type=NodePort --set ports.web.nodePort=30080 \
    --set ports.websecure.expose.default=false \
    --set ingressClass.isDefaultClass=true --wait
  # Application images from the local Docker engine: no registry needed.
  for image in "${IMAGES[@]}"; do
    docker image inspect "$image" >/dev/null 2>&1 || { echo "Missing $image: docker compose -f deploy/production/compose.yaml build" >&2; exit 1; }
    kind load docker-image --name "$CLUSTER" "$image"
  done
fi

helm upgrade --install docquery deploy/helm/docquery \
  --namespace "$NAMESPACE" --create-namespace \
  -f deploy/kind/values-kind.yaml \
  --set-file keycloak.realm=infra/keycloak/realm-production/docquery-realm.json \
  --wait --timeout 15m

helm test docquery --namespace "$NAMESPACE" --logs
echo
echo "DocQuery on kind: http://localhost:8088  (owner / member / viewer, password demo123)"
