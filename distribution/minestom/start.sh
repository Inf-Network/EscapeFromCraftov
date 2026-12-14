#!/usr/bin/env bash
# inf's mcm invokes this wrapper from ~/minecraft/craftov-test. The release is read-only.
set -euo pipefail
cd "$(dirname "$0")"
export CRAFTOV_AUTH=velocity
# This wrapper belongs only to the dedicated craftov-test backend.
export CRAFTOV_TEST_MAPS="${CRAFTOV_TEST_MAPS-true}"
export CRAFTOV_FORWARDING_FILE="${CRAFTOV_FORWARDING_FILE:-$HOME/minecraft/velocity/forwarding.secret}"
export CRAFTOV_PORT=21210 CRAFTOV_PACK_PORT=21211 CRAFTOV_WAIT_SECONDS=5
export CRAFTOV_CONTENT="$PWD/current/content" CRAFTOV_PACK_FILE="$PWD/current/craftov.zip"
test -s "$CRAFTOV_CONTENT/maps/proving.yml"
test -s "$CRAFTOV_PACK_FILE"
export JAVA_OPTS="-Djava.awt.headless=true -Dminestom.chunk-view-distance=6 -Xms128m -Xmx1024m -XX:+UseG1GC"
exec current/bin/craftov
