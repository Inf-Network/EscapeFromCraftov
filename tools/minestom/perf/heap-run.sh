#!/usr/bin/env bash
# Four interleaved pairs, one host at a time. Keep every attempt under the linked worktree.
set -euo pipefail
cd "$(dirname "$0")/../../.."
[[ -f .git && -d build/world-content && -f platform/minestom/build/install/craftov/lib/minestom.jar ]]
unset SCHEDULER_TRIAL CHECK_ADMISSION PROFILE JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS
out=$(mktemp -d "$PWD/build/heap-trial-XXXXXX")
echo "$out"
git rev-parse HEAD > "$out/base"
for label in before after after before before after after before; do
    if [[ $label == before ]]; then port=26215; else port=26216; fi
    for try in 1 2 3 4; do
        log=$(mktemp "$out/$label-XXXXXX")
        if HEAP_TRIAL=1 PACING=1 SPAWN_SEED=96488 PORT=$port node tools/minestom/perf/run.js "$label" >"$log" 2>&1; then
            status=ok
        else
            status=failed
        fi
        printf '%s\t%s\t%s\n' "$label" "$status" "${log##*/}" | tee -a "$out/attempts"
        if [[ $status == ok ]]; then break; fi
        cat "$log"
        grep -q 'had no visible guards' "$log" && [[ $try != 4 ]] || exit 1
    done
done
