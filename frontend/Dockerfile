# syntax=docker/dockerfile:1
# The Angular SPA as static files behind a small Caddy server (no TLS here: the edge proxy, Caddy on a
# VPS or a Kubernetes ingress, terminates HTTPS). Multi-arch: the build stage runs on the builder's own
# platform ($BUILDPLATFORM), its output is platform-independent.
FROM --platform=$BUILDPLATFORM node:24.19.0-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY angular.json tsconfig.json tsconfig.app.json .postcssrc.json ./
COPY public/ public/
COPY src/ src/
RUN npx ng build --configuration production

FROM caddy:2.11.4-alpine
COPY Caddyfile /etc/caddy/Caddyfile
COPY --from=build /app/dist/frontend/browser/ /srv/
# Runtime configuration, served as /config.json (see Caddyfile).
ENV OIDC_AUTHORITY=http://localhost:8180/realms/docquery \
    OIDC_CLIENT_ID=docquery-frontend \
    DEMO_ACCOUNTS_HINT="" \
    XDG_CONFIG_HOME=/tmp \
    XDG_DATA_HOME=/tmp
# A static site needs no state: run unprivileged (also on a read-only root filesystem with /tmp mounted).
USER 10001
EXPOSE 8080
