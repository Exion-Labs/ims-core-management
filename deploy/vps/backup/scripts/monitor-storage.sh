#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "${SCRIPT_DIR}/common.sh"

load_env

FREE_TIER_BYTES="${R2_FREE_TIER_BYTES:-10737418240}" # 10 GiB

REPO_BYTES="$(get_r2_bucket_bytes || echo 0)"
if [[ -z "${REPO_BYTES}" || "${REPO_BYTES}" -eq 0 ]]; then
  log_warn "Could not measure R2 bucket usage."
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
