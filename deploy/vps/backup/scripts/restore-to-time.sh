#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "${SCRIPT_DIR}/common.sh"

if [[ $# -lt 1 ]]; then
  echo "Usage: $0 \"<YYYY-MM-DD HH:MM:SS+TZ>\" [--in-place-prod]" >&2
  exit 1
fi

TARGET_TIME="$1"
MODE="${2:-isolated}"

load_env
acquire_lock
cd "${APP_DIR}"

if [[ "${MODE}" == "--in-place-prod" ]]; then
  echo "WARNING: This will OVERWRITE the live production volume (ims_pg_data) to ${TARGET_TIME}."
  read -r -p "Type OVERWRITE-IMS-PROD to continue: " confirm
  if [[ "${confirm}" != "OVERWRITE-IMS-PROD" ]]; then
    echo "Aborted."
    exit 1
  fi

  log_info "Stopping backend and postgres for in-place PITR to '${TARGET_TIME}'..."
  docker compose stop backend postgres || true

  docker compose run --rm --no-deps -u postgres --entrypoint pgbackrest postgres \
    --stanza="${STANZA}" \
    --delta \
    --type=time \
    --target="${TARGET_TIME}" \
    --target-action=promote \
    restore

  log_info "Starting postgres and waiting for recovery completion..."
  docker compose up -d postgres
  until docker exec "${PG_CONTAINER}" pg_isready -U "${DB_USER}" -d "${DB_NAME}" >/dev/null 2>&1; do sleep 1; done

  IN_RECOVERY="$(docker exec "${PG_CONTAINER}" psql -U "${DB_USER}" -d "${DB_NAME}" -Atc "SELECT pg_is_in_recovery();")"
  log_info "Postgres ready. pg_is_in_recovery=${IN_RECOVERY}. Validate data before starting backend."
  exit 0
fi

# Default: isolated PITR test container on 127.0.0.1:5433 with archive_mode=off
TEST_VOL="ims_pg_pitr_test"
TEST_CONTAINER="ims-postgres-pitr-test"
IMAGE_NAME="ims-postgres:17-alpine-pgbackrest"

log_info "Preparing isolated PITR restore to '${TARGET_TIME}' in volume '${TEST_VOL}'..."
docker rm -f "${TEST_CONTAINER}" >/dev/null 2>&1 || true
docker volume rm "${TEST_VOL}" >/dev/null 2>&1 || true
docker volume create "${TEST_VOL}" >/dev/null

# Ensure volume root is owned by postgres (UID/GID 70 in Alpine)
docker run --rm -v "${TEST_VOL}:/var/lib/postgresql/data" "${IMAGE_NAME}" \
  sh -c "chown -R 70:70 /var/lib/postgresql/data"

docker run --rm -u 70:70 \
  -v "${TEST_VOL}:/var/lib/postgresql/data" \
  -v "${SECRETS_DIR}/pgbackrest.conf:/etc/pgbackrest/pgbackrest.conf:ro" \
  --entrypoint pgbackrest \
  "${IMAGE_NAME}" \
  --stanza="${STANZA}" \
  --type=time \
  --target="${TARGET_TIME}" \
  --target-action=promote \
  restore

# Boot with archive_mode=off so test container NEVER pushes WALs/timelines to prod R2
docker run -d --name "${TEST_CONTAINER}" \
  -p "127.0.0.1:5433:5432" \
  -v "${TEST_VOL}:/var/lib/postgresql/data" \
  "${IMAGE_NAME}" \
  postgres -c archive_mode=off >/dev/null

until docker exec "${TEST_CONTAINER}" pg_isready -U "${DB_USER}" -d "${DB_NAME}" >/dev/null 2>&1; do sleep 1; done
IN_RECOVERY="$(docker exec "${TEST_CONTAINER}" psql -U "${DB_USER}" -d "${DB_NAME}" -Atc "SELECT pg_is_in_recovery();")"

log_info "Isolated PITR instance '${TEST_CONTAINER}' is UP on 127.0.0.1:5433 (pg_is_in_recovery=${IN_RECOVERY})."
echo "Inspect with: docker exec -it ${TEST_CONTAINER} psql -U ${DB_USER} -d ${DB_NAME}"
echo "Cleanup with: docker rm -f ${TEST_CONTAINER} && docker volume rm ${TEST_VOL}"
