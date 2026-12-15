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
  REPO_SIZE="$(pgbackrest_exec --output=json info | grep -o '"repository":{"delta":[0-9]*,"size":[0-9]*' | head -n1 || true)"
  log_info "FULL backup succeeded in ${DURATION}."
  ping_hc "${HC_PING_URL_BACKUP:-}" ""
  notify_telegram "IMS PostgreSQL · Full Backup SUCCESS
Stanza: ${STANZA}
Duration: ${DURATION}
${REPO_SIZE:+Repo: ${REPO_SIZE}}"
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
