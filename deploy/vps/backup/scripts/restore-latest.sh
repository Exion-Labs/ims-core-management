#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "${SCRIPT_DIR}/common.sh"

load_env
acquire_lock
cd "${APP_DIR}"

echo "WARNING: This will stop ims-backend & ims-postgres and restore the latest R2 backup + WAL into ims_pg_data."
read -r -p "Type RESTORE-LATEST-IMS-PROD to continue: " confirm
if [[ "${confirm}" != "RESTORE-LATEST-IMS-PROD" ]]; then
  echo "Aborted."
  exit 1
fi

log_info "Stopping backend and postgres..."
docker compose stop backend postgres || true

log_info "Restoring latest backup and replaying WAL for stanza '${STANZA}'..."
docker compose run --rm --no-deps -u postgres --entrypoint pgbackrest postgres \
  --stanza="${STANZA}" \
  --delta \
  --target-action=promote \
  restore

log_info "Starting postgres and waiting for readiness..."
docker compose up -d postgres
until docker exec "${PG_CONTAINER}" pg_isready -U "${DB_USER}" -d "${DB_NAME}" >/dev/null 2>&1; do sleep 1; done

docker exec "${PG_CONTAINER}" psql -U "${DB_USER}" -d "${DB_NAME}" -c "SELECT version(); SELECT pg_is_in_recovery();"
log_info "Restore complete. Verify data, then start backend when ready."
