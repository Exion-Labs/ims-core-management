#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "${SCRIPT_DIR}/common.sh"

load_env
acquire_lock

START_EPOCH="$(date +%s)"
ping_hc "${HC_PING_URL_BACKUP:-}" "/start"
log_info "Starting DIFF backup for stanza '${STANZA}'..."

if pgbackrest_exec --type=diff backup && pgbackrest_exec check; then
  END_EPOCH="$(date +%s)"
  DURATION="$(format_duration $((END_EPOCH - START_EPOCH)))"
  log_info "DIFF backup succeeded in ${DURATION}."
  ping_hc "${HC_PING_URL_BACKUP:-}" ""
  notify_telegram "IMS PostgreSQL · Differential Backup SUCCESS
Stanza: ${STANZA}
Duration: ${DURATION}"
else
  END_EPOCH="$(date +%s)"
  DURATION="$(format_duration $((END_EPOCH - START_EPOCH)))"
  log_error "DIFF backup FAILED after ${DURATION}."
  ping_hc "${HC_PING_URL_BACKUP:-}" "/fail"
  notify_telegram "CRITICAL: IMS PostgreSQL Differential Backup FAILED
Stanza: ${STANZA}
Duration: ${DURATION}
Check VPS logs: ${LOG_FILE}"
  exit 1
fi
