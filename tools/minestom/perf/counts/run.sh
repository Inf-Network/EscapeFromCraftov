#!/bin/bash
# Opt into the #456 observers without changing the default #434 run.
set -euo pipefail
cd "$(dirname "$0")/../../../.."
[[ -f .git && -d build/paired-paper/libraries ]]
perf=tools/minestom/perf
PAIRED_PROBES=$(bash "$perf/counts/compile.sh")
export PAIRED_PROBES
output=$(mktemp "$PWD/build/counts-launch-XXXXXX")
bash "$perf/paired-run.sh" | tee "$output"
series=$(head -n 1 "$output")
if [[ ${PAIRED_GRAPHICS:-0} == 1 ]]; then
  python3 -B "$perf/counts/report.py" --graphics "$series"
else
  python3 -B "$perf/counts/report.py" "$series"
fi
python3 -B "$perf/counts/test_report.py" "$series/paired-456.json"
