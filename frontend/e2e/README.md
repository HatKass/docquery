# End-to-end tests (Playwright)

The e2e tests drive a real browser against the **whole running stack**: nothing is mocked. They sign
in through Keycloak, upload a sample document, wait for the worker to index it (live status over
SSE), ask the chat model, open the citation, delete with the confirm dialog, check role-based UI, and
scan pages for accessibility problems (axe, WCAG 2.1 A/AA) and horizontal scrolling at desktop and
phone width.

| File | Covers |
|---|---|
| `auth.spec.ts` | sign-in (authorization code + PKCE), guard for signed-out visitors, sign-out and back navigation |
| `documents-and-chat.spec.ts` | upload → READY, streamed grounded answer with citation, citation viewer, delete; declining an unanswerable question |
| `roles-and-layout.spec.ts` | viewer is read-only; no serious axe violations and no horizontal scroll on every page; phone navigation |

Projects: `desktop` (1280×800, every test) and `mobile` (Pixel 7, tests tagged `@responsive`).

## Running

1. Start the stack (from the repo root): `docker compose up -d`, a native Ollama with
   `nomic-embed-text` and the chat model, then api-service and ingestion-worker
   (`./mvnw spring-boot:run` in each) and the frontend (`npm start`).
2. Once, install the browser: `npx playwright install chromium`.
3. Run:

```bash
cd frontend
npm run e2e
npm run e2e:report
```

A global setup checks first that the app, API, worker and Keycloak answer, and tells you what to start
if not. Environment overrides: `E2E_BASE_URL`, `E2E_KEYCLOAK_URL`, `E2E_WORKER_HEALTH_URL`,
`E2E_DEMO_PASSWORD`.

## What they leave behind

Uploaded files are deleted again, and the roles test deletes the workspace it creates. The chat tests
leave their conversations in the demo workspace and use about 2 of the owner's 50 daily questions per
run. The tests do not rely on the demo data being unchanged: they create what they need.

## In CI: the production stack with the stub chat model

CI (`e2e` job) starts the **production** Compose stack (`deploy/production`) on `https://localhost:8443`:
Caddy with its own CA, Keycloak in production mode with the production realm, two api-service replicas,
CPU embeddings in Ollama, and `CHAT_PROVIDER=stub`: api-service's deterministic extractive model, which
quotes the best-matching source sentence with its citation. Retrieval, streaming, citations and storage
are real; the answers are deterministic, need no API key and cost nothing. The same run locally:

```bash
sh deploy/production/configure-local-trial.sh --chat stub   # an existing .env: only the chat model changes
docker compose -f deploy/production/compose.yaml up -d --build --wait --wait-timeout 900
cd frontend
E2E_BASE_URL=https://localhost:8443 E2E_KEYCLOAK_URL=https://localhost:8443/keycloak/realms/docquery \
  E2E_WORKER_HEALTH_URL=none E2E_IGNORE_HTTPS_ERRORS=1 NODE_TLS_REJECT_UNAUTHORIZED=0 npm run e2e
```

`E2E_IGNORE_HTTPS_ERRORS` lets the browser accept Caddy's local certificate; `E2E_WORKER_HEALTH_URL=none`
skips the worker check (not published in production; Compose waits for it).
