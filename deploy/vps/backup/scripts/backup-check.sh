#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "${SCRIPT_DIR}/common.sh"

load_env
acquire_lock

log_info "Running pgBackRest check for stanza '${STANZA}'..."
pgbackrest_exec check

if [[ "${1:-}" == "--verify" ]]; then
  log_info "Running pgBackRest repository verify for stanza '${STANZA}'..."
  pgbackrest_exec verify
fi

log_info "Backup check completed successfully."
