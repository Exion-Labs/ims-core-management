#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "${SCRIPT_DIR}/common.sh"

load_env
cd "${APP_DIR}"

# Works whether ims-postgres is running or stopped (e.g. during DR)
if docker ps --format '{{.Names}}' | grep -qx "${PG_CONTAINER}"; then
  pgbackrest_exec info "$@"
else
  docker compose run --rm --no-deps --entrypoint pgbackrest postgres --stanza="${STANZA}" info "$@"
fi
