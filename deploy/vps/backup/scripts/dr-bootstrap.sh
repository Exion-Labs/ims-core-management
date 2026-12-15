#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "${SCRIPT_DIR}/common.sh"

cd "${APP_DIR}"

log_info "=== IMS Disaster Recovery Bootstrap ==="

if ! command -v docker >/dev/null 2>&1; then
  log_error "Docker is not installed on this server."
  exit 1
fi

if [[ ! -f "${ENV_FILE}" ]]; then
  log_error "Missing ${ENV_FILE}. Restore your escrowed backup.env to ${SECRETS_DIR}/backup.env (chmod 600) first."
  exit 1
fi

log_info "Step 1: Rendering pgbackrest.conf from secrets/backup.env..."
"${SCRIPT_DIR}/render-config.sh"

log_info "Step 2: Building ims-postgres:17-alpine-pgbackrest image..."
docker compose build postgres

log_info "Step 3: Listing available backups in R2..."
"${SCRIPT_DIR}/restore-list.sh"

log_info "Step 4: Restoring latest backup into fresh ims_pg_data volume..."
"${SCRIPT_DIR}/restore-latest.sh"

log_info "Step 5: Validating Flyway schema and extensions..."
docker exec "${PG_CONTAINER}" psql -U "${DB_USER}" -d "${DB_NAME}" -c \
  "SELECT extname, extversion FROM pg_extension; SELECT count(*) AS flyway_migrations FROM flyway_schema_history;"

log_info "Bootstrap complete. Trigger GitHub Actions 'deploy-prod.yml' (or start backend with production env) to bring the application online."
