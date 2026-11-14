# DocQuery on a local kind cluster

Tests the Helm chart (`deploy/helm/docquery`) on a throwaway Kubernetes cluster in Docker. The public
demo itself runs on a single server with Docker Compose (`deploy/production`, docs/deployment.md).

Needs Docker, [kind](https://kind.sigs.k8s.io), kubectl and Helm (Windows: `winget install Kubernetes.kind Helm.Helm`).
From the repository root:

```bash
docker compose -f deploy/production/compose.yaml build   # docquery/{api-service,ingestion-worker,frontend}:local
./deploy/kind/up.sh                                       # cluster + Traefik + chart + helm test (~10 min the first time)
```

Then open <http://localhost:8088> and sign in as `owner`, `member`, `viewer` or `admin` (password
`demo123`; kind only). What `up.sh` does:

1. creates the cluster `docquery` from [`kind-config.yaml`](kind-config.yaml) (node port 30080 → `localhost:8088`);
2. installs Traefik (pinned chart version) as the ingress controller on that node port;
3. loads the three locally built application images into the node (third-party images are pulled by the node);
4. installs the chart with [`values-kind.yaml`](values-kind.yaml) and the production realm
   (`--set-file keycloak.realm=infra/keycloak/realm-production/docquery-realm.json`), waits for every pod;
5. runs `helm test` (API, worker and frontend answer inside the cluster).

Useful afterwards:

```bash
kubectl -n docquery get pods
sh deploy/production/smoke-test.sh http://localhost:8088          # public surface: metrics and admin console blocked
kubectl -n docquery port-forward svc/docquery-keycloak 8180:8080   # Keycloak admin console
./deploy/kind/up.sh --upgrade                                      # re-install after chart changes
kind delete cluster --name docquery
```
