# 0017. Deployment: one VPS with Docker Compose and Caddy; a Helm chart for Kubernetes

- **Status:** Accepted
- **Date:** 2026-11-14

## Context

The public demo should run on one small Linux server (e.g. an Oracle Cloud Always Free Ampere A1 with
12 GB RAM, ARM64, or a paid x86 VPS with 8 GB), cost (almost) nothing, and be safe to leave open to the
internet with shared demo accounts. Kubernetes is the expected production platform for a client, so the
same images must deploy there too; a local kind cluster is the test bed.

## Decision

**Images.** Three images (api-service, ingestion-worker, frontend), multi-arch `linux/amd64` +
`linux/arm64`, built with `docker buildx bake` (`docker-bake.hcl`). Build stages run on the builder's own
platform (`FROM --platform=$BUILDPLATFORM`): jars and the Angular bundle are platform-independent, so only
the thin runtime stage is emulated. The frontend is static files behind Caddy and reads its OIDC settings
at runtime from `/config.json`, so one image serves any domain. Third-party images are pinned versions
that exist for both architectures.

**VPS: Docker Compose + Caddy** (`deploy/production`). One origin for everything, HTTPS by Caddy (Let's
Encrypt), allow-list routing: the app, `/api/*` (unbuffered for SSE, balanced over every api-service
replica), `/actuator/health*`, and only Keycloak's `/keycloak/realms/*` and `/keycloak/resources/*`.
Everything else under `/actuator` (metrics, ADR 0014) and `/keycloak` (admin console) answers 404.
Keycloak runs in production mode with a separate production realm (no `docquery-dev-cli` password-grant
client, no account console, passwords from the environment). Admin tools listen on 127.0.0.1 only (SSH
tunnel). Required secrets use `${VAR:?}` so the stack cannot start with defaults. Observability is an
optional profile with a mandatory Grafana password. Memory limits are set per container; the measured
footprint is documented in docs/deployment.md.

**Chat and embeddings.** A cloud chat model (Claude Haiku 5.5 by default, `CHAT_PROVIDER=anthropic`),
because small local models did not follow the grounding rules reliably enough (evaluation results);
embeddings stay `nomic-embed-text` on CPU in an Ollama container, so indexing needs no GPU, costs nothing
and documents never leave the server for it.

**Cost safety in layers.** Prepaid provider credits with auto-reload off (the hard ceiling), a
platform-wide daily spending cap in the application (`DAILY_SPEND_LIMIT_USD`, default USD 0.05: questions
pause until midnight UTC with a friendly message), per-user daily quotas with admin overrides, and small
upload and workspace limits for the shared demo accounts.

**Kubernetes: a Helm chart** (`deploy/helm/docquery`) with the same routing rules as an Ingress
allow-list, two api-service replicas by default (live updates fan out, ADR 0016), probes, non-root
read-only containers, generated secrets that survive upgrades, and optional bundled single-node
infrastructure that can be swapped for managed services (`*.enabled=false` + `external`). It is installed
and smoke-tested on kind (`deploy/kind/up.sh`); the demo itself runs on the VPS.

**CI** runs the Playwright suite against the production Compose stack on `https://localhost` with the
deterministic stub chat model, builds the images for both architectures, and lints the chart.

## Consequences

- One server, one command to deploy, one origin (no CORS, one certificate); the server costs USD 0 (Always
  Free) to about USD 10 per month, model usage is bounded by the cap.
- Single points of failure everywhere on the VPS (one Postgres, one Kafka broker): acceptable for a demo,
  documented as a limitation; backups are a `pg_dump` and a volume copy.
- The bundled chart infrastructure is intentionally simple (single replicas, no operators); a real cluster
  should use managed Postgres/Kafka/S3 or operators (CloudNativePG, Strimzi).
- The spending cap is an estimate from recorded tokens and is checked before each question, so it can be
  exceeded by the answers already streaming when it is reached; the prepaid credit stays the hard limit.
