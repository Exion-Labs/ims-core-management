#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "${SCRIPT_DIR}/common.sh"

load_env
cd "${APP_DIR}"

echo "WARNING: This will stop ims-backend & ims-postgres and restore the latest R2 backup + WAL into ims_pg_data."
read -r -p "Type RESTORE-LATEST-IMS-PROD to continue: " confirm
if [[ "${confirm}" != "RESTORE-LATEST-IMS-PROD" ]]; then
  echo "Aborted."
  exit 1
fi

acquire_lock
trap release_lock EXIT

log_info "Stopping backend and postgres..."
docker compose stop backend postgres || true

log_info "Restoring latest backup and replaying WAL for stanza '${STANZA}'..."
docker compose run --rm --no-deps -u postgres --entrypoint pgbackrest postgres \
  --stanza="${STANZA}" \
  --delta \
  restore

log_info "Starting postgres and waiting for recovery promotion..."
docker compose up -d postgres
wait_for_pg_ready_and_promoted "${PG_CONTAINER}"

docker exec "${PG_CONTAINER}" psql -U "${DB_USER}" -d "${DB_NAME}" -c "SELECT version(); SELECT pg_is_in_recovery();"
log_info "Restore complete. Verify data, then start backend when ready."
