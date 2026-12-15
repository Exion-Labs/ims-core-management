#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "${SCRIPT_DIR}/common.sh"

load_env

FREE_TIER_BYTES="${R2_FREE_TIER_BYTES:-10737418240}" # 10 GiB
INFO_JSON="$("${SCRIPT_DIR}/backup-info.sh" --output=json)"

# Extract total repository size (bytes) from pgBackRest JSON without requiring jq
REPO_BYTES="$(echo "${INFO_JSON}" | grep -o '"repository":{"delta":[0-9]*,"size":[0-9]*' | head -n1 | sed -E 's/.*"size":([0-9]+).*/\1/' || echo 0)"
if [[ -z "${REPO_BYTES}" || "${REPO_BYTES}" -eq 0 ]]; then
  log_warn "Could not parse repository size from pgBackRest info."
  exit 0
fi

PCT=$((REPO_BYTES * 100 / FREE_TIER_BYTES))
USED_MB=$((REPO_BYTES / 1048576))
LIMIT_MB=$((FREE_TIER_BYTES / 1048576))

log_info "R2 repository usage: ${USED_MB} MB / ${LIMIT_MB} MB (${PCT}%)."

if [[ "${PCT}" -ge 95 ]]; then
  notify_telegram "CRITICAL: R2 Backup Storage at ${PCT}% (${USED_MB} MB / ${LIMIT_MB} MB). Upgrade R2 plan or adjust retention immediately."
elif [[ "${PCT}" -ge 85 ]]; then
  notify_telegram "HIGH WARNING: R2 Backup Storage at ${PCT}% (${USED_MB} MB / ${LIMIT_MB} MB). Review retention and R2 billing."
elif [[ "${PCT}" -ge 70 ]]; then
  notify_telegram "WARNING: R2 Backup Storage at ${PCT}% (${USED_MB} MB / ${LIMIT_MB} MB)."
fi
