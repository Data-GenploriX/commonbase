#!/usr/bin/env bash
# Opt-in real MySQL acceptance harness for governance M9/M10 (task-82).
#
# Starts/reuses two ISOLATED MySQL 8.4 containers on the compose.dev network:
#   commonbase-real-mysql       lower_case_table_names=0, port 13306, db commonbase_t82
#   commonbase-real-mysql-lci1  lower_case_table_names=1, port 13307, db commonbase_t82_lci
# and runs the JUnit class RealMySqlGovernanceIntegrationTest inside the dev
# maven container against those servers plus the dedicated PostgreSQL test
# database commonbase_v1_t82. The dev database `commonbase` and other projects'
# databases are never touched. Real test databases r82_* are created and
# dropped by the test itself.
#
# Usage (from anywhere, with Docker Desktop running):
#   bash scripts/real-mysql-governance-acceptance.sh
# Optional environment overrides:
#   COMMONBASE_REAL_MYSQL_LOG   log path (default: ../commonbase-v1-real-mysql.log,
#                               i.e. ../commonbase-v1-real-mysql.log relative to the repository root)
#   COMMONBASE_REAL_MYSQL_PG_DB dedicated PG test database (default commonbase_v1_t82)
#   REAL_MYSQL_TEST_CLASSES     comma-separated test classes (default the real MySQL class)
#   REAL_MYSQL_STOP_AFTER=1     stop both MySQL containers after the run
#
# The containers stay running after a successful run for inspection unless
# REAL_MYSQL_STOP_AFTER=1. This harness does not commit or push anything.
set -euo pipefail

cd "$(dirname "$0")/.."
REPO_ROOT="$(pwd)"
LOG="${COMMONBASE_REAL_MYSQL_LOG:-../commonbase-v1-real-mysql.log}"
PG_DB="${COMMONBASE_REAL_MYSQL_PG_DB:-commonbase_v1_t82}"
TEST_CLASSES="${REAL_MYSQL_TEST_CLASSES:-RealMySqlGovernanceIntegrationTest}"
MYSQL_IMAGE="${MYSQL_IMAGE:-docker.m.daocloud.io/library/mysql:8.4}"
MAIN="commonbase-real-mysql"
LCI="commonbase-real-mysql-lci1"
NETWORK="commonbase-dev-net"

MYSQL_URL="jdbc:mysql://${MAIN}:3306/commonbase_t82?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8"
LCI_URL="jdbc:mysql://${LCI}:3306/commonbase_t82_lci?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8"

docker compose -f compose.dev.yml up -d postgres maven >/dev/null

if ! docker ps -a --format '{{.Names}}' | grep -qx "$MAIN"; then
  docker run -d --name "$MAIN" --network "$NETWORK" -p 127.0.0.1:13306:3306 \
    -e MYSQL_ROOT_PASSWORD=cb_t82_root_pw \
    -e MYSQL_DATABASE=commonbase_t82 \
    -e MYSQL_USER=commonbase_t82 \
    -e MYSQL_PASSWORD=cb_t82_app_pw \
    "$MYSQL_IMAGE" --character-set-server=utf8mb4 --collation-server=utf8mb4_0900_ai_ci >/dev/null
fi
if ! docker ps -a --format '{{.Names}}' | grep -qx "$LCI"; then
  docker run -d --name "$LCI" --network "$NETWORK" -p 127.0.0.1:13307:3306 \
    -e MYSQL_ROOT_PASSWORD=cb_t82_lci_root_pw \
    -e MYSQL_DATABASE=commonbase_t82_lci \
    -e MYSQL_USER=commonbase_t82_lci \
    -e MYSQL_PASSWORD=cb_t82_lci_app_pw \
    -v commonbase-real-mysql-lci1-data:/var/lib/mysql \
    "$MYSQL_IMAGE" --lower-case-table-names=1 \
    --character-set-server=utf8mb4 --collation-server=utf8mb4_0900_ai_ci >/dev/null
fi
docker start "$MAIN" >/dev/null
docker start "$LCI" >/dev/null

wait_mysql() {
  local container="$1" password="$2" deadline=$((SECONDS + 180))
  while (( SECONDS < deadline )); do
    if docker exec "$container" mysql -uroot -p"$password" -N -e 'SELECT 1' >/dev/null 2>&1; then
      return 0
    fi
    sleep 3
  done
  echo "MySQL container $container did not become ready" >&2
  return 1
}
wait_mysql "$MAIN" cb_t82_root_pw
wait_mysql "$LCI" cb_t82_lci_root_pw

if ! docker exec commonbase-dev-postgres psql -U commonbase -d commonbase -Atc \
    "SELECT 1 FROM pg_database WHERE datname = '${PG_DB}'" | grep -q 1; then
  docker exec commonbase-dev-postgres psql -U commonbase -d commonbase -v ON_ERROR_STOP=1 \
    -c "CREATE DATABASE ${PG_DB} OWNER commonbase" \
    -c "COMMENT ON DATABASE ${PG_DB} IS 'task-82 governance real MySQL and M9/M10 acceptance test database'"
fi

echo "Real MySQL acceptance:"
echo "  main: $(docker exec "$MAIN" mysql -uroot -pcb_t82_root_pw -N -e 'SELECT VERSION(), @@lower_case_table_names' 2>/dev/null)"
echo "  lci1: $(docker exec "$LCI" mysql -uroot -pcb_t82_lci_root_pw -N -e 'SELECT VERSION(), @@lower_case_table_names' 2>/dev/null)"
echo "  PG test db: ${PG_DB}"
echo "  log: ${LOG}"

set +e
docker compose -f compose.dev.yml exec -T \
  -e SPRING_DATASOURCE_URL="jdbc:postgresql://postgres:5432/${PG_DB}" \
  -e SPRING_DATASOURCE_USERNAME=commonbase \
  -e SPRING_DATASOURCE_PASSWORD=commonbase_dev \
  -e COMMONBASE_TEST_MYSQL_URL="$MYSQL_URL" \
  -e COMMONBASE_TEST_MYSQL_USERNAME=root \
  -e COMMONBASE_TEST_MYSQL_PASSWORD=cb_t82_root_pw \
  -e COMMONBASE_TEST_MYSQL_LCI_URL="$LCI_URL" \
  -e COMMONBASE_TEST_MYSQL_LCI_USERNAME=root \
  -e COMMONBASE_TEST_MYSQL_LCI_PASSWORD=cb_t82_lci_root_pw \
  maven mvn -B -ntp -pl commonbase-app -am test \
    -Dtest="$TEST_CLASSES" -Dsurefire.failIfNoSpecifiedTests=false 2>&1 | tee "$LOG"
status=${PIPESTATUS[0]}
set -e

if [[ "${REAL_MYSQL_STOP_AFTER:-0}" == "1" ]]; then
  docker stop "$MAIN" "$LCI" >/dev/null
fi
echo "Real MySQL acceptance exit status: ${status} (log: ${LOG})"
exit "$status"
