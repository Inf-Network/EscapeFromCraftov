#!/bin/sh
set -eu
CDPATH= cd -P "$(dirname "$0")"
# Keep a local trial independent of any proxy and competition configuration in the shell.
unset CRAFTOV_TOURNAMENT_ROSTER CRAFTOV_BRIDGE_FILE CRAFTOV_FORWARDING_FILE CRAFTOV_PUBLIC_DIR
export CRAFTOV_AUTH=local CRAFTOV_PORT=26142 CRAFTOV_PACK_PORT=26211 CRAFTOV_WAIT_SECONDS=5
export CRAFTOV_CONTENT="$PWD/content" CRAFTOV_PACK_FILE="$PWD/craftov.zip"
export CRAFTOV_OPTS=-Djava.awt.headless=true
exec sh ./bin/craftov
