#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$(cd "${SCRIPT_DIR}/../.." && pwd)"
SECRETS_DIR="${APP_DIR}/secrets"
ENV_FILE="${SECRETS_DIR}/backup.env"
LOG_DIR="${APP_DIR}/backup/logs"
LOCK_FILE="/tmp/ims-pgbackrest.lock"
STANZA="${PGBACKREST_STANZA:-ims}"
PG_CONTAINER="${PG_CONTAINER:-ims-postgres}"
BACKEND_CONTAINER="${BACKEND_CONTAINER:-ims-backend}"
DB_USER="${DB_USER:-ims}"
DB_NAME="${POSTGRES_DB:-ims}"

mkdir -p "${LOG_DIR}"
LOG_FILE="${LOG_DIR}/pgbackrest-ops.log"

load_env() {
  if [[ ! -f "${ENV_FILE}" ]]; then
    echo "[ERROR] Missing ${ENV_FILE}. Create it from backup/docs/BACKUP.md first." >&2
    exit 1
  fi
  set -a
  # shellcheck disable=SC1090
  source "${ENV_FILE}"
  set +a
}

_log() {
  local level="$1"
  shift
  local ts
  ts="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
  local msg="[${ts}] [${level}] $*"
  echo "${msg}" | tee -a "${LOG_FILE}" >&2
}

log_info()  { _log "INFO" "$@"; }
log_warn()  { _log "WARN" "$@"; }
log_error() { _log "ERROR" "$@"; }

acquire_lock() {
  exec 9>"${LOCK_FILE}"
  if ! flock -n 9; then
    log_error "Another pgBackRest operation is already running (lock: ${LOCK_FILE})."
    exit 1
  fi
}

release_lock() {
  exec 9>&- 2>/dev/null || true
}

notify_telegram() {
  local message="$1"
  if [[ -z "${TELEGRAM_BOT_TOKEN:-}" || -z "${TELEGRAM_CHAT_ID:-}" ]]; then
    return 0
  fi
  if ! curl -fsS --max-time 10 -X POST \
    "https://api.telegram.org/bot${TELEGRAM_BOT_TOKEN}/sendMessage" \
    -d "chat_id=${TELEGRAM_CHAT_ID}" \
    --data-urlencode "text=${message}" >/dev/null 2>&1; then
    log_warn "Failed to deliver Telegram notification."
  fi
}

ping_hc() {
  local url="${1:-}"
  local suffix="${2:-}"
  if [[ -z "${url}" ]]; then
    return 0
  fi
  if ! curl -fsS --max-time 10 -m 10 --retry 2 "${url}${suffix}" >/dev/null 2>&1; then
    log_warn "Failed to ping Healthchecks URL (${suffix:-ok})."
  fi
}

format_duration() {
  local secs="$1"
  printf "%02d:%02d:%02d" $((secs / 3600)) $(((secs % 3600) / 60)) $((secs % 60))
}

pgbackrest_exec() {
  docker exec -u postgres "${PG_CONTAINER}" pgbackrest --stanza="${STANZA}" "$@"
}

get_r2_bucket_bytes() {
  local summary
  if ! summary="$(AWS_ACCESS_KEY_ID="${R2_ACCESS_KEY_ID}" AWS_SECRET_ACCESS_KEY="${R2_SECRET_ACCESS_KEY}" \
    docker run --rm -e AWS_ACCESS_KEY_ID -e AWS_SECRET_ACCESS_KEY \
    amazon/aws-cli --endpoint-url "https://${R2_ACCOUNT_ID}.r2.cloudflarestorage.com" \
    s3 ls "s3://${R2_BUCKET}" --recursive --summarize 2>/dev/null)"; then
    return 1
  fi
  echo "${summary}" | awk '/Total Size:/ {print $3}' | tail -n1
}

wait_for_pg_ready_and_promoted() {
  local container="$1"
  local ready_timeout="${RESTORE_WAIT_TIMEOUT_SECS:-120}"
  local promote_timeout="${RECOVERY_PROMOTE_TIMEOUT_SECS:-120}"
  local elapsed=0

  while true; do
    if [[ "$(docker inspect -f '{{.State.Running}}' "${container}" 2>/dev/null || echo false)" != "true" ]]; then
      log_error "Container '${container}' exited before becoming ready. Recent logs:"
      docker logs --tail=50 "${container}" >&2 || true
      return 1
    fi
    if docker exec "${container}" pg_isready -U "${DB_USER}" -d "${DB_NAME}" >/dev/null 2>&1; then
      break
    fi
    if (( elapsed >= ready_timeout )); then
      log_error "Timed out after ${ready_timeout}s waiting for '${container}' pg_isready. Recent logs:"
      docker logs --tail=50 "${container}" >&2 || true
      return 1
    fi
    sleep 1
    elapsed=$((elapsed + 1))
  done

  elapsed=0
  while true; do
    if [[ "$(docker inspect -f '{{.State.Running}}' "${container}" 2>/dev/null || echo false)" != "true" ]]; then
      log_error "Container '${container}' exited during recovery promotion. Recent logs:"
      docker logs --tail=50 "${container}" >&2 || true
      return 1
    fi
    local in_recovery
    in_recovery="$(docker exec "${container}" psql -U "${DB_USER}" -d "${DB_NAME}" -Atc "SELECT pg_is_in_recovery();" 2>/dev/null || echo "err")"
    if [[ "${in_recovery}" == "f" ]]; then
      return 0
    fi
    if (( elapsed >= promote_timeout )); then
      log_error "Timed out after ${promote_timeout}s waiting for '${container}' to finish recovery (pg_is_in_recovery=${in_recovery}). Recent logs:"
      docker logs --tail=50 "${container}" >&2 || true
      return 1
    fi
    sleep 1
    elapsed=$((elapsed + 1))
  done
}
