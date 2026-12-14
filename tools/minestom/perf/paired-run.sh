#!/bin/bash
# Start a fresh driver and host for each leg. Preserve all logs on failure.
set -euo pipefail
cd "$(dirname "$0")/../../.."
[[ -f .git && -d build/paired-paper ]]
series=$(mktemp -d "$PWD/build/paired-series-XXXXXX")
echo "$series"
for order in 'paper minestom' 'minestom paper' 'paper minestom'; do
  tag=$(node -p "require('node:crypto').randomBytes(5).toString('hex')")
  for engine in $order; do
    node tools/minestom/perf/paired.js "$engine" "$tag" | tee -a "$series/legs"
  done
done
