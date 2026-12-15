#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "${SCRIPT_DIR}/common.sh"

load_env

DISK_WARN_PCT="${DISK_WARN_PCT:-80}"
WAL_WARN_MB="${WAL_WARN_MB:-1024}"
WAL_STALE_MINUTES="${WAL_STALE_MINUTES:-30}"
STATE_FILE="${LOG_DIR}/wal-monitor.state"

ISSUES=()

# 1. Check root filesystem usage
DISK_PCT="$(df -P / | awk 'NR==2 {gsub("%",""); print $5}')"
if [[ "${DISK_PCT}" -ge "${DISK_WARN_PCT}" ]]; then
  ISSUES+=("Root disk usage is ${DISK_PCT}% (threshold: ${DISK_WARN_PCT}%).")
fi

# 2. Check Postgres container running
FAILED_COUNT="unknown"
WAL_MB="unknown"
if ! docker ps --format '{{.Names}}' | grep -qx "${PG_CONTAINER}"; then
  ISSUES+=("Container '${PG_CONTAINER}' is not running.")
else
  # 3. Check pg_stat_archiver (guard against set -e so failures still alert)
  if ! ARCHIVER_ROW="$(docker exec "${PG_CONTAINER}" psql -U "${DB_USER}" -d "${DB_NAME}" -Atc \
    "SELECT failed_count, COALESCE(EXTRACT(EPOCH FROM (now() - last_archived_time))::bigint, -1), COALESCE(last_failed_wal, '') FROM pg_stat_archiver;" 2>&1)"; then
    ISSUES+=("Failed to query pg_stat_archiver in '${PG_CONTAINER}': ${ARCHIVER_ROW}")
  else
    IFS='|' read -r FAILED_COUNT LAST_ARCHIVED_AGE LAST_FAILED_WAL <<< "${ARCHIVER_ROW}"

    PREV_FAILED=0
    if [[ -f "${STATE_FILE}" ]]; then
      PREV_FAILED="$(cat "${STATE_FILE}" 2>/dev/null || echo 0)"
    fi
    echo "${FAILED_COUNT}" > "${STATE_FILE}"

    if [[ "${FAILED_COUNT}" -gt "${PREV_FAILED}" ]]; then
      ISSUES+=("WAL archive failure detected (failed_count: ${PREV_FAILED} -> ${FAILED_COUNT}, last_failed_wal: ${LAST_FAILED_WAL}).")
    fi

    # Alert on stale archiving only when pending .ready WAL segments exist
    if ! READY_COUNT="$(docker exec "${PG_CONTAINER}" sh -c "find /var/lib/postgresql/data/pg_wal/archive_status -maxdepth 1 -name '*.ready' | wc -l" 2>&1)"; then
      ISSUES+=("Failed to inspect pending WAL archive status in '${PG_CONTAINER}': ${READY_COUNT}")
    elif [[ "${READY_COUNT}" -gt 0 && "${LAST_ARCHIVED_AGE}" -gt $((WAL_STALE_MINUTES * 60)) ]]; then
      ISSUES+=("${READY_COUNT} pending WAL segment(s) unarchived for $((LAST_ARCHIVED_AGE / 60)) minutes (threshold: ${WAL_STALE_MINUTES}m).")
    fi
  fi

  # 4. Check pg_wal directory size inside container
  if ! WAL_MB="$(docker exec "${PG_CONTAINER}" sh -c "du -sm /var/lib/postgresql/data/pg_wal | awk '{print \$1}'" 2>&1)"; then
    ISSUES+=("Failed to inspect pg_wal disk usage in '${PG_CONTAINER}': ${WAL_MB}")
    WAL_MB="unknown"
  elif [[ "${WAL_MB}" -ge "${WAL_WARN_MB}" ]]; then
    ISSUES+=("pg_wal size is ${WAL_MB} MB (threshold: ${WAL_WARN_MB} MB) — check R2 archiving.")
  fi
fi

if [[ ${#ISSUES[@]} -gt 0 ]]; then
  MSG="CRITICAL: IMS PostgreSQL WAL/Disk Alert"
  for issue in "${ISSUES[@]}"; do
    MSG+=$'\n- '"${issue}"
  done
  log_error "${MSG}"
  ping_hc "${HC_PING_URL_WAL:-}" "/fail"
  notify_telegram "${MSG}"
  exit 1
fi

log_info "WAL monitor OK (disk=${DISK_PCT}%, pg_wal=${WAL_MB}MB, failed_count=${FAILED_COUNT})."
ping_hc "${HC_PING_URL_WAL:-}" ""
