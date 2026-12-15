#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "${SCRIPT_DIR}/common.sh"

load_env
acquire_lock

START_EPOCH="$(date +%s)"
ping_hc "${HC_PING_URL_BACKUP:-}" "/start"
log_info "Starting FULL backup for stanza '${STANZA}'..."

if pgbackrest_exec --type=full backup && pgbackrest_exec check; then
  END_EPOCH="$(date +%s)"
  DURATION="$(format_duration $((END_EPOCH - START_EPOCH)))"
  BUCKET_BYTES="$(get_r2_bucket_bytes || true)"
  REPO_LINE=""
  if [[ -n "${BUCKET_BYTES}" && "${BUCKET_BYTES}" -gt 0 ]]; then
    REPO_LINE="Repo: $((BUCKET_BYTES / 1048576)) MB total in R2"
  fi
  log_info "FULL backup succeeded in ${DURATION}."
  ping_hc "${HC_PING_URL_BACKUP:-}" ""
  notify_telegram "IMS PostgreSQL · Full Backup SUCCESS
Stanza: ${STANZA}
Duration: ${DURATION}
${REPO_LINE}"
else
  END_EPOCH="$(date +%s)"
  DURATION="$(format_duration $((END_EPOCH - START_EPOCH)))"
  log_error "FULL backup FAILED after ${DURATION}."
  ping_hc "${HC_PING_URL_BACKUP:-}" "/fail"
  notify_telegram "CRITICAL: IMS PostgreSQL Full Backup FAILED
Stanza: ${STANZA}
Duration: ${DURATION}
Check VPS logs: ${LOG_FILE}"
  exit 1
fi
