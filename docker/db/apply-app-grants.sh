#!/bin/sh
# Re-assert least-privilege grants on an already-migrated database.
#
# Runs as the migration owner through the one-shot `db-grants` compose service
# after Flyway has created/upgraded the schema. Idempotent; passwords are never
# printed.
#
# Required environment:
#   PGHOST, PGDATABASE, PGUSER (migration owner), PGPASSWORD
set -eu

: "${PGHOST:?PGHOST is required}"
: "${PGDATABASE:?PGDATABASE is required}"
: "${PGUSER:?PGUSER (migration owner) is required}"
: "${PGPASSWORD:?PGPASSWORD (migration owner password) is required}"

echo "db-grants: applying runtime least-privilege grants on database ${PGDATABASE}"
psql -X -q -v ON_ERROR_STOP=1 -f /opt/commonbase-db/apply-app-grants.sql
echo "db-grants: done"
