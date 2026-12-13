#!/bin/bash
# One database + one role per service, so no service can read another's data.
# Runs by itself once, on the first start of an empty data volume (docker-entrypoint-initdb.d). It is idempotent, so it is also
# run on a RUNNING server to add databases that came later (deploy/staging/deploy.sh does this on every deploy):
#   docker compose exec -T postgres bash /docker-entrypoint-initdb.d/init-databases.sh
# A role or database that already exists is left as it is (its password is not changed).
set -euo pipefail

create_db() {
  local db="$1" user="$2" pass="$3"
  if [ -z "$pass" ]; then
    echo "init-databases: no password for ${user}; skipping ${db}" >&2
    return 0
  fi
  psql -v ON_ERROR_STOP=1 -q --username "$POSTGRES_USER" --dbname postgres -v user="$user" -v pass="$pass" -v db="$db" <<'SQL'
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'user', :'pass') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'user') \gexec
SELECT format('CREATE DATABASE %I OWNER %I', :'db', :'user') WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = :'db') \gexec
SELECT format('REVOKE ALL ON DATABASE %I FROM PUBLIC', :'db') \gexec
SQL
}

create_db kratos       kratos       "${KRATOS_DB_PASSWORD:-}"
create_db users        users_svc    "${USER_DB_PASSWORD:-}"
create_db notification notif_svc    "${NOTIFICATION_DB_PASSWORD:-}"
create_db infisical    infisical    "${INFISICAL_DB_PASSWORD:-}"
create_db registry     registry_svc "${REGISTRY_DB_PASSWORD:-}"
create_db partners     partners_svc "${PARTNERS_DB_PASSWORD:-}"
create_db payments     payments_svc "${PAYMENTS_DB_PASSWORD:-}"
