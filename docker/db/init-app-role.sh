#!/bin/sh
# Create or normalize the runtime application role and establish baseline
# database/schema privileges and default privileges.
#
# Runs as the migration owner through the one-shot `db-init` compose service
# (POSTGRES_USER/POSTGRES_PASSWORD). It is idempotent and safe to rerun on an
# existing database. Passwords are never printed.
#
# Required environment:
#   PGHOST, PGDATABASE, PGUSER (migration owner), PGPASSWORD,
#   COMMONBASE_APP_DB_PASSWORD (password for the fixed runtime role commonbase_app)
set -eu

: "${COMMONBASE_APP_DB_PASSWORD:?COMMONBASE_APP_DB_PASSWORD is required}"
: "${PGHOST:?PGHOST is required}"
: "${PGDATABASE:?PGDATABASE is required}"
: "${PGUSER:?PGUSER (migration owner) is required}"
: "${PGPASSWORD:?PGPASSWORD (migration owner password) is required}"

echo "db-init: ensuring runtime role commonbase_app on database ${PGDATABASE}"

psql -X -q -v ON_ERROR_STOP=1 <<'SQL'
\getenv app_password COMMONBASE_APP_DB_PASSWORD

-- Create the runtime login role once; normalize attributes and password on
-- every run so the role stays unprivileged and matches the deployment secret.
SELECT 'CREATE ROLE commonbase_app'
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'commonbase_app') \gexec

SELECT format(
    'ALTER ROLE commonbase_app WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L',
    :'app_password'
) \gexec

-- The runtime role may connect to this database only. DDL rights stay with
-- the migration owner / DBA; no CREATE privilege is ever granted to the app.
SELECT format('GRANT CONNECT ON DATABASE %I TO commonbase_app', current_database()) \gexec
SQL

# Default privileges for future objects plus least-privilege grants on objects
# that already exist. On a fresh database the table/sequence grants are a no-op
# until Flyway (running as the migration owner) creates the schema; on an
# existing deployment this is what lets the runtime role start immediately.
psql -X -q -v ON_ERROR_STOP=1 -f /opt/commonbase-db/apply-app-grants.sql

echo "db-init: done"
