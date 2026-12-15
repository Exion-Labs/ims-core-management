#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "${SCRIPT_DIR}/common.sh"

NO_RETENTION=false
if [[ "${1:-}" == "--no-retention" ]]; then
  NO_RETENTION=true
fi

load_env

TEMPLATE_FILE="${APP_DIR}/postgres/pgbackrest.conf.template"
OUTPUT_FILE="${SECRETS_DIR}/pgbackrest.conf"

if [[ ! -f "${TEMPLATE_FILE}" ]]; then
  log_error "Missing template: ${TEMPLATE_FILE}"
  exit 1
fi

for var in R2_BUCKET R2_ACCOUNT_ID R2_ACCESS_KEY_ID R2_SECRET_ACCESS_KEY PGBACKREST_CIPHER_PASS; do
  if [[ -z "${!var:-}" ]]; then
    log_error "Required variable ${var} is empty in ${ENV_FILE}"
    exit 1
  fi
done

if [[ "${NO_RETENTION}" == "true" ]]; then
  RETENTION_BLOCK="# Retention disabled during initial verification"
else
  RETENTION_BLOCK=$'repo1-retention-full-type=count\nrepo1-retention-full='"${RETENTION_FULL:-2}"$'\nrepo1-retention-archive-type=full'
fi

content="$(<"${TEMPLATE_FILE}")"
content="${content//'${R2_BUCKET}'/${R2_BUCKET}}"
content="${content//'${R2_ACCOUNT_ID}'/${R2_ACCOUNT_ID}}"
content="${content//'${R2_ACCESS_KEY_ID}'/${R2_ACCESS_KEY_ID}}"
content="${content//'${R2_SECRET_ACCESS_KEY}'/${R2_SECRET_ACCESS_KEY}}"
content="${content//'${PGBACKREST_CIPHER_PASS}'/${PGBACKREST_CIPHER_PASS}}"
content="${content//'${RETENTION_BLOCK}'/${RETENTION_BLOCK}}"
content="${content//'${DB_USER}'/${DB_USER:-ims}}"
content="${content//'${POSTGRES_DB}'/${POSTGRES_DB:-ims}}"

umask 027
printf '%s\n' "${content}" > "${OUTPUT_FILE}"
chmod 640 "${OUTPUT_FILE}"

# Alpine postgres runs as UID/GID 70 inside the container
if ! chgrp 70 "${OUTPUT_FILE}" 2>/dev/null; then
  if command -v sudo >/dev/null 2>&1; then
    sudo chgrp 70 "${OUTPUT_FILE}"
  else
    log_warn "Could not chgrp 70 on ${OUTPUT_FILE}. Ensure container GID 70 can read it."
  fi
fi

log_info "Rendered ${OUTPUT_FILE} (retention_disabled=${NO_RETENTION})."
