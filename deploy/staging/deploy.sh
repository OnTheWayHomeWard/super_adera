#!/usr/bin/env bash
# Runs ON the staging server (called by the deploy job in .github/workflows/ci.yml, or by hand as the deploy user):
#   /opt/adera/deploy/staging/deploy.sh [git-ref]
# Brings /opt/adera to the staging branch, pulls the images CI just pushed, restarts what changed and checks health.
# The data (Docker volumes) is never touched.
set -euo pipefail
# Everything is inside main so bash has read the whole script before git replaces this file.
main() {
cd /opt/adera
REF="${1:-origin/staging}"
COMPOSE=(docker compose -f docker-compose.yml -f docker-compose.staging.yml)

git fetch --quiet origin
git reset --quiet --hard "$REF"        # ignored files (htpasswd, CREDENTIALS.md) are kept
echo "at $(git log --oneline -1)"

"${COMPOSE[@]}" pull --quiet notification-service user-service registry-service partner-service payment-service partner-portal \
  backoffice edge bridge-lab developers caddy
# Databases added after the first start (partners, payments ...): init-databases.sh is idempotent, so run it on the running
# server every time (it creates only what is missing). Postgres first, so it has the new passwords in its environment.
"${COMPOSE[@]}" up -d postgres
for _ in $(seq 1 30); do "${COMPOSE[@]}" exec -T postgres pg_isready -q -U "${POSTGRES_USER:-adera_admin}" && break; sleep 2; done
"${COMPOSE[@]}" exec -T postgres bash /docker-entrypoint-initdb.d/init-databases.sh
"${COMPOSE[@]}" up -d --remove-orphans
# Caddy keeps running across deploys and mounts the Caddyfile as a single file: a git pull replaces the file, so the
# container keeps seeing the old one. Restart Caddy (a few seconds) only when the Caddyfile really changed.
if [ "$(sha256sum < deploy/staging/Caddyfile)" != "$("${COMPOSE[@]}" exec -T caddy cat /etc/caddy/Caddyfile 2>/dev/null | sha256sum)" ]; then
  echo "Caddyfile changed: restarting caddy"; "${COMPOSE[@]}" restart caddy
fi
# Kratos reads its config from the mounted infra/kratos folder; restart it when that folder changed so every setting
# (also the ones Kratos does not hot-reload) takes effect. The last applied hash lives outside git.
KRATOS_SHA="$(find infra/kratos -type f -print0 | sort -z | xargs -0 sha256sum | sha256sum | cut -d' ' -f1)"
mkdir -p .deploy-state
if [ "$KRATOS_SHA" != "$(cat .deploy-state/kratos.sha 2>/dev/null)" ]; then
  echo "Kratos config changed: restarting kratos"; "${COMPOSE[@]}" restart kratos && echo "$KRATOS_SHA" > .deploy-state/kratos.sha
fi
# APISIX caches the containers' addresses; recreated services get new ones.
"${COMPOSE[@]}" restart apisix

check() {   # name url
  for _ in $(seq 1 60); do
    if curl -fsS -o /dev/null "$2"; then echo "ok   $1"; return 0; fi
    sleep 5
  done
  echo "FAIL $1 ($2)"; return 1
}
fail=0
check notification-service http://127.0.0.1:8085/actuator/health || fail=1
check user-service         http://127.0.0.1:8086/actuator/health || fail=1
check registry-service     http://127.0.0.1:8087/actuator/health || fail=1
check partner-service      http://127.0.0.1:8084/actuator/health || fail=1
check payment-service      http://127.0.0.1:8089/actuator/health || fail=1
check partner-portal       http://127.0.0.1:9080/partners/       || fail=1
check gateway+backoffice   http://127.0.0.1:9080/backoffice/     || fail=1
check docs                 "http://${STAGING_PUBLIC_IP:-157.245.133.250}:8090/" || fail=1
check developers           https://developers.157-245-133-250.sslip.io/ || fail=1
"${COMPOSE[@]}" ps --format '{{.Service}}\t{{.Status}}'
docker image prune -f >/dev/null
return $fail
}
main "$@"
exit $?
