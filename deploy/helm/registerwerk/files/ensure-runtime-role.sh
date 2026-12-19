#!/bin/sh
# Idempotent creation/refresh of the RUNTIME database login (T6-17).
#
# Two logins, two jobs:
#   * migrator / owner  = $POSTGRES_USER (DB_USER in compose). Owns the schema; used ONLY by Flyway
#                         (spring.flyway.user / password in the backend).
#   * runtime           = $DB_APP_USER (default registerwerk_app, the role name the baseline
#                         migration assumes). DML only: no ownership, no DDL, and the baseline migration (V1__initial_schema.sql) withholds
#                         UPDATE/DELETE/TRUNCATE on audit_event and its partitions, so the
#                         audit WORM defences actually bind the application.
#
# The role is created here (before Flyway ever runs) because a database cannot authenticate a
# role it does not have. Grants live in the baseline migration (V1__initial_schema.sql) so every environment gets identical privileges.
# Safe to re-run on every `docker compose up` (it also rotates the password). Not mounted into
# /docker-entrypoint-initdb.d: it is executed by the one-shot `db-roles` compose service so it also
# works against an existing data volume.
#
# Creating a role needs a superuser (or CREATEROLE). Where the schema owner is one (compose), leave DB_OWNER unset.
# Where it is not (the Helm chart's bundled PostgreSQL), connect as the superuser and name the owner in DB_OWNER:
# the script then also creates the audit reader role and hands both roles to the owner, which the baseline
# migration needs and could not do itself.
#
# Env: POSTGRES_USER (login to connect as), DB_OWNER (schema owner, default POSTGRES_USER), POSTGRES_DB (default
#      registerwerk), DB_APP_USER (default registerwerk_app), DB_APP_PASSWORD (required); PGHOST / PGPASSWORD for a
#      remote server.
set -eu

: "${POSTGRES_USER:?POSTGRES_USER (the login to connect as) must be set}"
: "${DB_APP_PASSWORD:?DB_APP_PASSWORD (runtime login password) must be set}"
POSTGRES_DB="${POSTGRES_DB:-registerwerk}"
DB_APP_USER="${DB_APP_USER:-registerwerk_app}"
DB_OWNER="${DB_OWNER:-$POSTGRES_USER}"

if [ "$DB_APP_USER" = "$DB_OWNER" ] || [ "$DB_APP_USER" = "$POSTGRES_USER" ]; then
  echo "refusing: the runtime login ($DB_APP_USER) must differ from the schema owner ($DB_OWNER)" >&2
  exit 1
fi

psql -v ON_ERROR_STOP=1 --no-psqlrc --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
     -v app_user="$DB_APP_USER" -v owner="$DB_OWNER" -v admin="$POSTGRES_USER" <<'SQL'
\getenv app_password DB_APP_PASSWORD
SELECT format('CREATE ROLE %I', :'app_user')
 WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'app_user') \gexec
SELECT format('ALTER ROLE %I LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L',
              :'app_user', :'app_password') \gexec
SELECT format('GRANT CONNECT ON DATABASE %I TO %I', current_database(), :'app_user') \gexec
-- Only for an owner that is not the login running this script (see the header).
SELECT 'CREATE ROLE registerwerk_audit_reader NOLOGIN'
 WHERE :'owner' <> :'admin' AND NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'registerwerk_audit_reader') \gexec
SELECT format('GRANT %I, registerwerk_audit_reader TO %I WITH ADMIN OPTION', :'app_user', :'owner')
 WHERE :'owner' <> :'admin' \gexec
SQL
echo "runtime login '$DB_APP_USER' ready (schema owner / migrator: '$DB_OWNER')"
