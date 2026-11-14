# Deployment

DocQuery deploys in two ways from the same multi-arch images (linux/amd64 + linux/arm64):

| | Where | Files | Use |
|---|---|---|---|
| **Single server** | any Linux VPS, x86_64 or ARM64 | [`deploy/production`](../deploy/production) | the public demo: Docker Compose behind Caddy (automatic HTTPS) |
| **Kubernetes** | any cluster; tested on kind | [`deploy/helm/docquery`](../deploy/helm/docquery), [`deploy/kind`](../deploy/kind) | showing the Kubernetes path; a client's cluster |

Design decisions: [ADR 0017](adr/0017-deployment-vps-compose-caddy-and-helm.md) (deployment, cost safety)
and [ADR 0016](adr/0016-live-update-fan-out-with-postgres-listen-notify.md) (live updates across replicas).

---

## 1. Single server with Docker Compose + Caddy

### What runs

```mermaid
flowchart LR
  internet((Internet)) -->|80/443| caddy[Caddy<br/>HTTPS, routing]
  caddy -->|/| fe[frontend<br/>static SPA]
  caddy -->|/api/*, /actuator/health| api[api-service x N]
  caddy -->|/keycloak/realms/*, /resources/*| kc[Keycloak]
  api --> pg[(Postgres + pgvector)]
  api --> kafka[(Kafka KRaft)]
  api --> s3[(SeaweedFS S3)]
  api -->|query embeddings| ollama[Ollama<br/>nomic-embed-text, CPU]
  api -->|answers| cloud[[Claude Haiku 5.5<br/>Anthropic API]]
  worker[ingestion-worker] --> kafka
  worker --> pg
  worker --> s3
  worker --> ollama
  kc --> pg
```

Only Caddy is reachable from the internet. Postgres, the Keycloak admin console and Grafana listen on
`127.0.0.1` only (use an SSH tunnel). What Caddy routes, and what it refuses:

| Path | Goes to | Why |
|---|---|---|
| `/` and client routes | frontend | the Angular app; `/config.json` carries the Keycloak URL |
| `/api/*` | api-service (all replicas) | unbuffered, so streamed answers and live status arrive at once |
| `/actuator/health*` | api-service | liveness/readiness for uptime checks, **no details** (`HEALTH_SHOW_DETAILS=never`) |
| `/actuator/*` (everything else, e.g. `prometheus`) | **404** | metrics stay inside the Docker network (ADR 0014) |
| `/keycloak/realms/*`, `/keycloak/resources/*` | Keycloak | sign-in pages, tokens, OIDC discovery |
| `/keycloak/*` (admin console) | **404** | admin console only on `http://localhost:8180/keycloak/admin` through a tunnel |

### Server requirements

| | Minimum | Comfortable |
|---|---|---|
| RAM | 6 GB (core stack, see measured usage below) | 8 GB, or 12 GB with the observability profile |
| CPU | 2 vCPU | 4 vCPU (Oracle Cloud Always Free Ampere A1: 4 OCPU / 24 GB maximum, split as you like) |
| Disk | 20 GB | 50 GB |
| OS | any Linux with Docker Engine 25+ and the Compose plugin | Ubuntu 24.04 LTS |
| Network | ports 80 and 443 open; a DNS name (A/AAAA record) pointing at the server | |

### Step by step

1. **DNS**: create an `A` (and `AAAA` if you have IPv6) record, e.g. `docquery.example.com`, pointing at
   the server's public IP. On Oracle Cloud also open 80/443 in the VCN security list *and* in the
   instance firewall (`sudo iptables`/`firewalld`, the Oracle images block them by default).
2. **Docker**: install Docker Engine with the Compose plugin (`docs.docker.com/engine/install/ubuntu`).
3. **Code**: `git clone https://github.com/HatKass/docquery.git /opt/docquery && cd /opt/docquery`
   (the stack mounts a few config files from the repository).
4. **Configuration**:

   ```bash
   cp deploy/production/env.example deploy/production/.env
   sh deploy/production/generate-secrets.sh        # fills every CHANGE_ME with a random secret
   nano deploy/production/.env                      # DOCQUERY_DOMAIN, ACME_EMAIL, ANTHROPIC_API_KEY
   ```

   The owner and admin passwords are in the same file (`grep -E '^(DEMO_OWNER|ADMIN)_PASSWORD='`).
5. **Images**: either build on the server (native architecture, ~10 minutes on 4 cores)

   ```bash
   docker compose -f deploy/production/compose.yaml build
   ```

   or build multi-arch images once on your laptop and push them to a registry
   (`REGISTRY=ghcr.io/<you> VERSION=0.9.0 docker buildx bake --push`, see [`docker-bake.hcl`](../docker-bake.hcl))
   and set `DOCQUERY_IMAGE_PREFIX=ghcr.io/<you>` and `DOCQUERY_VERSION=0.9.0` in `.env`.
6. **Start**:

   ```bash
   docker compose -f deploy/production/compose.yaml up -d --wait --wait-timeout 900
   ```

   The first start pulls `nomic-embed-text` (~270 MB) and lets Keycloak build its production
   configuration; allow a few minutes. Caddy gets the certificate on the first request.
7. **Check the public surface**:

   ```bash
   sh deploy/production/smoke-test.sh https://docquery.example.com
   ```

   It expects the app, health, sign-in and `/config.json` to answer, and `/actuator/prometheus`,
   `/actuator/env` and the Keycloak admin console to be 404 from the internet.
8. **Sign in** as `viewer` or `member` (password `demo123`), as `owner`, or as `admin` (Admin page).

Updating: `git pull`, then `docker compose -f deploy/production/compose.yaml up -d --build --wait`
(or bump `DOCQUERY_VERSION` and `pull`). Flyway migrates the database on api-service start.

### Admin access through an SSH tunnel

```bash
ssh -L 8180:localhost:8180 -L 5432:localhost:5432 -L 3000:localhost:3000 you@server
# Keycloak admin console: http://localhost:8180/keycloak/admin  (KEYCLOAK_ADMIN_USER / KEYCLOAK_ADMIN_PASSWORD)
# psql:                   psql -h localhost -U docquery docquery  (POSTGRES_PASSWORD)
# Grafana (profile):      http://localhost:3000                   (GRAFANA_ADMIN_USER / GRAFANA_ADMIN_PASSWORD)
```

### Port conflicts (POSTGRES_PORT)

The production stack publishes Postgres on `127.0.0.1:${POSTGRES_PORT}` (default 5432) for backups and
psql. If the server, or your laptop for a local trial, already runs PostgreSQL on 5432 (or 5433),
Compose fails with "port is already allocated": set another port in `deploy/production/.env`, e.g.
`POSTGRES_PORT=55432`, and tunnel that port instead. Only the host port changes; the services talk to
`postgres:5432` inside the network. `KEYCLOAK_ADMIN_PORT` (8180) and `GRAFANA_PORT` (3000) work the same
way. (The local development stack has the same setting in the repo-root `.env`.)

### Trying the production stack on your laptop

`configure-local-trial.sh` writes a `.env` for `https://localhost:8443` (Caddy's own CA: accept the
browser warning), two api-service replicas, the demo passwords `demo123`, generous quotas and random
infrastructure secrets. You choose who answers questions:

| `--chat` | Who answers | Needs | Cost |
| --- | --- | --- | --- |
| `stub` (default, CI) | nobody: answers are **simulated** (the source sentence sharing the most words with the question) | nothing | free |
| `ollama` | the Ollama installed **natively** on your machine, through `http://host.docker.internal:11434` (`TRIAL_OLLAMA_URL`); model `llama3.2:3b` (`TRIAL_OLLAMA_CHAT_MODEL`) | `ollama pull llama3.2:3b` on the host, Ollama running | free |
| `anthropic` | Claude Haiku 5.5 | `ANTHROPIC_API_KEY` in your environment or the repository's `.env` (copied, never printed) | paid, under the USD 0.05 daily cap |

```bash
sh deploy/production/configure-local-trial.sh --chat ollama
docker compose -f deploy/production/compose.yaml up -d --build --wait --wait-timeout 900
sh deploy/production/smoke-test.sh https://localhost:8443
```

With `--chat ollama` only the chat model runs on the host (its GPU, its models; nothing is downloaded
into Docker for chat). Embeddings always stay in the stack's own Ollama container
(`OLLAMA_BASE_URL`), the one the ingestion worker indexes with: questions and documents must be
embedded by the same Ollama and model, or retrieval quietly gets worse. `OLLAMA_CHAT_BASE_URL` is
what separates the two; leave it empty to use one Ollama for both.

**Test mode.** With `CHAT_PROVIDER=stub` no AI model is connected. The chat shows a banner ("Test
mode: answers are simulated; no AI model is connected") and both api-service replicas log
`TEST MODE: CHAT_PROVIDER=stub ...` as a warning once startup is complete. The stub's "I couldn't find this in
your documents" only means that no source sentence shares two words with the question: it cannot read
a French CV for an English question, for example. It does **not** mean retrieval failed. Check
retrieval separately (`GET /api/workspaces/{id}/search?q=...`) before suspecting it.

**An existing `.env` is never overwritten without `--force`**, because its secrets already live in the
volumes: Postgres and Keycloak store their database passwords on first start, so a `.env` with new
secrets no longer matches them, and Keycloak fails to reach its database. So:

| You want to | Run | Keeps data? |
| --- | --- | --- |
| switch the chat model | `configure-local-trial.sh --chat ollama` (or `stub`, `anthropic`), then `docker compose ... up -d --wait` | yes: only `CHAT_PROVIDER` and the chat settings change |
| start over | `configure-local-trial.sh --force`, then `docker compose ... down -v` and `up` | no: volumes (documents, accounts) are deleted |

`sh deploy/production/test-configure-local-trial.sh` tests all of this on a throwaway copy (CI runs it).

### Observability on the server (optional)

```bash
# in deploy/production/.env: TELEMETRY_EXPORT_ENABLED=true
docker compose -f deploy/production/compose.yaml --profile observability up -d
```

Prometheus scrapes every api-service replica inside the network, Tempo and Loki receive traces and
logs, Grafana (with the committed dashboards) listens on `127.0.0.1:3000` only and requires
`GRAFANA_ADMIN_PASSWORD`: the local `admin_local` credentials never reach a server. Adds roughly 1 GB.

### Backups

```bash
docker compose -f deploy/production/compose.yaml exec -T postgres pg_dumpall -U docquery | gzip > docquery-$(date +%F).sql.gz
docker run --rm -v docquery-prod_object-storage-data:/data -v "$PWD":/backup alpine tar czf /backup/files-$(date +%F).tgz -C /data .
```

### Scaling api-service

`API_REPLICAS=2` in `.env` runs two api-service containers; Caddy balances `/api` across them
(health-checked, re-resolved every 5 s) and live updates reach browsers on either replica through
PostgreSQL LISTEN/NOTIFY (ADR 0016). Each replica needs ~0.5 GB.

---

## 2. Safe public demo

The demo has shared accounts anybody can use, so the design assumes visitors will try to break it:

| Risk | Protection |
|---|---|
| Visitors use the cloud model a lot | per-user daily question quota (shared accounts share it: `QUOTA_DAILY_QUESTIONS_PER_USER=20`), **platform-wide daily spending cap** `DAILY_SPEND_LIMIT_USD=0.05`, prepaid credits (below) |
| Visitors upload a lot | 5 uploads per day per account, 10 MB per file, 25 documents per workspace, 1 workspace per account |
| Visitors lock others out or take over an account | the production realm has **no account console roles** (no password or profile change), registration and "forgot password" are off, brute-force lockouts are temporary (max. 15 min) |
| Visitors delete or vandalize the demo workspace | the published accounts are `member` (upload/delete documents) and `viewer` (read, ask); `owner` and `admin` have secret passwords; a nightly **demo reset** restores everything |
| Visitors read other people's data | tenant isolation (ADR 0004): every account only sees the workspaces it belongs to |
| Prompt injection in uploaded files | documents are data, never instructions (ADR 0012); answers are grounded and cited |
| Scraping internals | `/actuator/*` except health and the Keycloak admin console are not routed; health shows no details |
| Password-grant scripting against Keycloak | the production realm has **no `docquery-dev-cli` client**; only the browser code flow with PKCE exists |

Accounts in the production realm ([`infra/keycloak/realm-production`](../infra/keycloak/realm-production)):

| Account | Password | Role | Advertise? |
|---|---|---|---|
| `viewer` | `DEMO_PASSWORD` (default `demo123`) | VIEWER in the demo workspace | yes |
| `member` | `DEMO_PASSWORD` | MEMBER in the demo workspace | yes |
| `owner` | `DEMO_OWNER_PASSWORD` (secret) | OWNER of the demo workspace | no |
| `admin` | `ADMIN_PASSWORD` (secret) | platform admin (Admin page: usage, spend vs cap, per-user question limits) | no |

The sign-in page shows `DEMO_ACCOUNTS_HINT` (default "member or viewer, password demo123").

### Resetting the demo

```bash
docker compose -f deploy/production/compose.yaml --profile tools run --rm demo-reset
```

The reset (api-service's `DemoResetCommand`) deletes every workspace the demo accounts created (except
the demo workspace), empties the demo workspace (documents with their chunks and stored files,
conversations), restores its name and its three members (removing anyone else), clears today's
question/upload counters of the demo accounts, and uploads the documents in [`/sample-data`](../sample-data)
again (the worker indexes them within a minute). It never touches the usage ledger, so the spending
cap keeps counting what was spent today, and it leaves other users' (e.g. the admin's) workspaces alone.

Nightly at 03:00 UTC with cron on the server:

```bash
0 3 * * * cd /opt/docquery && docker compose -f deploy/production/compose.yaml --profile tools run --rm demo-reset >> /var/log/docquery-demo-reset.log 2>&1
```

### Changing demo passwords

Keycloak imports the realm only on its first start. After that, change passwords in the admin console
(tunnel, *Users → member → Credentials*), or start over with an empty Keycloak database:
`docker compose ... exec postgres psql -U docquery -c 'DROP DATABASE keycloak WITH (FORCE)' -c 'CREATE DATABASE keycloak OWNER keycloak'`
and restart Keycloak.

Regenerating `.env` (`generate-secrets.sh` on a fresh copy, or `configure-local-trial.sh --force`)
does **not** change any password once the volumes exist. Keycloak keeps the users it imported, and
Postgres keeps the passwords from its first start. A new `POSTGRES_PASSWORD` or `KEYCLOAK_DB_PASSWORD`
in `.env` only breaks the connection to the database. Change passwords where they are stored (the
admin console above, or `ALTER ROLE ... PASSWORD` in psql *and* `.env`), or delete the volumes
(`down -v`, all data is lost) and start again.

---

## 3. Costs

### Model choice for the demo

The demo uses **Claude Haiku 5.5** (`CHAT_PROVIDER=anthropic`, `ANTHROPIC_CHAT_MODEL=claude-haiku-5-5`).
The local models fail too often on what the demo shows off (evaluation, [results](../evaluation/results/README.md)):
llama3.2:3b passes 75 % of the answer checks with 3 padded answers and a resisted injection only half
the time; qwen2.5:7b passes 94 % but needs a GPU the server does not have (p95 68 s on CPU+GPU). A
small cloud model answers in seconds without a GPU at a fraction of a cent. Its own row in the
comparison table comes from running the evaluation with the key (one command, ~USD 0.01):

```powershell
./evaluation/run-cloud-evaluation.ps1          # Windows / PowerShell
./evaluation/run-cloud-evaluation.sh           # Linux / macOS
```

If Haiku 5.5 misattributes facts between documents (the handbook vs CV case the local models fail), the
grounding prompt is tightened and the evaluation re-run before the demo goes public.

### What one answer costs

Claude Haiku 5.5: USD 0.10 per million input tokens and USD 0.50 per million output tokens (prompts up
to 100K tokens; ours are ~2K). A typical answer: ~1,700 prompt tokens (rules, 5 sources, recent history)
and ~150 answer tokens, plus a short query rewrite for follow-ups:

| | Tokens | Cost |
|---|---|---|
| prompt | ~1,700 | USD 0.00017 |
| answer | ~150 | USD 0.000075 |
| **per question** | | **≈ USD 0.00025** |
| daily cap USD 0.05 | | ≈ 200 questions per day, for everyone together |
| a month at the cap every day | | ≤ USD 1.50 |

Embeddings run locally (nomic-embed-text in Ollama): USD 0. Questions without relevant sources never
call the model.

### Layers of protection

1. **Prepaid credits, auto-reload off** (Anthropic Console → Billing): buy e.g. USD 5 of credits and
   leave auto-reload disabled. That is the hard ceiling: when the credit is used up, the API refuses and
   DocQuery shows "The language model is not available right now". Use a dedicated API key for the demo
   (Console → API keys, its own workspace with a monthly spend limit if offered).
2. **Daily spending cap** in DocQuery: `DAILY_SPEND_LIMIT_USD` (default 0.05). Today's estimated spend
   (all workspaces, chat + embeddings, priced with `USAGE_PRICES`) is checked before every question; once
   it is reached, questions pause until midnight UTC and users see "This demo has used up its AI budget
   for today…". Admins see the spend against the cap on the Admin page. A cloud model without a price
   in `USAGE_PRICES` stops api-service at startup, so the cap can never silently count it as free.
3. **Per-user daily question quota** with **admin overrides** (Admin page → Users & limits → Daily
   questions): raise it for yourself, lower it for an account that is abused.
4. **Upload, document and workspace limits** for the shared accounts.

The cap is an estimate from recorded tokens and is checked before each question, so it can be exceeded
by the answers already streaming at that moment (a fraction of a cent each). Verify prices against the
provider's pricing page when they change and update `USAGE_PRICES`.

### Server

| Option | Price | Notes |
|---|---|---|
| Oracle Cloud Always Free, Ampere A1 (ARM64) | USD 0 | up to 4 OCPU / 24 GB; capacity is sometimes scarce in popular regions |
| Hetzner / Netcup / OVH 8 GB x86 or ARM VPS | ~EUR 6-12 / month | |
| Domain | ~USD 10 / year | or a free subdomain from your DNS provider |

---

## 4. Measured memory

Measured with `docker stats` on 2026-11-14 (Docker Desktop, x86_64), the production stack with **two
api-service replicas**, right after the full Playwright suite and a demo reset (4 sample documents
indexed). Limits are the `mem_limit` values in `compose.yaml`; the JVM services size their heap from
the limit, so usage grows towards it under load but cannot exceed it.

| Container | Used | Limit |
|---|---|---|
| keycloak | 602 MiB | 768 MiB |
| ollama (nomic-embed-text loaded) | 679 MiB | 1 GiB |
| kafka | 448 MiB | 768 MiB |
| api-service (replica 1) | 395 MiB | 768 MiB |
| api-service (replica 2) | 428 MiB | 768 MiB |
| ingestion-worker | 414 MiB | 768 MiB |
| postgres | 126 MiB | 1 GiB |
| object-storage (SeaweedFS) | 67 MiB | 512 MiB |
| caddy | 50 MiB | 128 MiB |
| frontend | 36 MiB | 64 MiB |
| **Core stack** | **≈ 3.2 GiB** | 7.3 GiB |
| observability profile: grafana / loki / prometheus / tempo | 331 / 79 / 74 / 38 MiB | 512 MiB each |
| **With observability** | **≈ 3.7 GiB** | 9.3 GiB |

So the target "under ~8 GB" holds with a wide margin: an 8 GB VPS runs the core stack with 2
api-service replicas (one replica: about 2.8 GiB), and a 12 GB Ampere A1 runs everything including
observability. Measured on x86_64; on ARM64 the same images use about the same memory (the JVMs and
Ollama size themselves the same way), only CPU speed differs. Add ~1-2 GB for the OS and page cache.

---

## 5. Kubernetes (Helm chart, tested on kind)

The chart in [`deploy/helm/docquery`](../deploy/helm/docquery) deploys the three services plus optional
single-node infrastructure (Postgres + pgvector, Kafka, SeaweedFS, Keycloak, Ollama). For a real cluster,
disable those (`postgres.enabled=false` …) and point `*.external` at managed services.

What it shows: two api-service replicas with a PodDisruptionBudget (live updates fan out, ADR 0016),
startup/readiness/liveness probes, non-root containers with read-only root filesystems, generated
secrets that survive upgrades (`lookup`), init containers that wait for dependencies instead of
crash-looping, and an **Ingress allow-list** with the same rules as Caddy (no `/actuator/prometheus`, no
Keycloak admin console).

### Run it on kind

Needs Docker, [kind](https://kind.sigs.k8s.io), kubectl and Helm. From the repository root:

```bash
docker compose -f deploy/production/compose.yaml build      # the three images, tagged docquery/*:local
./deploy/kind/up.sh                                          # cluster + Traefik ingress + chart + helm test
```

`up.sh` creates the cluster `docquery` ([`kind-config.yaml`](../deploy/kind/kind-config.yaml)), installs
Traefik as the ingress controller on `http://localhost:8088`, loads the images into the node, installs
the chart with [`values-kind.yaml`](../deploy/kind/values-kind.yaml) (stub chat model, demo passwords
`demo123`) and runs `helm test`. Then open http://localhost:8088 and sign in as `owner` / `demo123`.

```bash
kubectl -n docquery get pods
sh deploy/production/smoke-test.sh http://localhost:8088   # same public-surface checks as on the VPS
./deploy/kind/up.sh --upgrade                               # after changing the chart
kind delete cluster --name docquery
```

Values worth knowing: `publicUrl`, `ingress.host/className/tls`, `chat.provider`, `secrets.*`
(or `secrets.existingSecret`), `usage.*`, `apiService.replicas`, `*.enabled` / `*.external`.
