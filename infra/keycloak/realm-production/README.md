# Production realm

`docquery-realm.json` is imported by Keycloak in the production Compose stack (`deploy/production`) and
by the Helm chart (`deploy/helm/docquery`, passed with `--set-file keycloak.realm=...`). It differs from
the local-development realm in `../realm`:

| | Local (`../realm`) | Production (this folder) |
|---|---|---|
| `docquery-dev-cli` (password grant for curl/tests) | yes | **no** |
| `outsider` test user | yes | no |
| Frontend redirect URIs / web origins | `http://localhost:4200` | `${DOCQUERY_PUBLIC_URL}` only |
| Passwords | `demo123` for everyone | `${DEMO_PASSWORD}` (member, viewer — published for the public demo), `${DEMO_OWNER_PASSWORD}`, `${ADMIN_PASSWORD}` (secret) |
| Account console (change password / profile) | default | **no roles for it**: the shared demo accounts cannot be taken over |
| Brute-force protection | on | on, temporary lockouts only (max. 15 min), so nobody can lock the shared accounts permanently |

Keycloak replaces the `${VAR}` placeholders with environment variables of the Keycloak container when
it imports the realm. The import runs only when the realm does not exist yet: after changing this file
or a password variable, change the users in the admin console or re-create the Keycloak database (see
docs/deployment.md, "Changing demo passwords").

The user ids are fixed and match the api-service demo seed (`db/demo/R__demo_workspace.sql`), so the
demo users land in the demo workspace with the right roles on first sign-in.
