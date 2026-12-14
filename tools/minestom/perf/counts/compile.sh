#!/bin/bash
# Both probes compile against the exact libraries used by this worktree's paired driver.
set -euo pipefail
cd "$(dirname "$0")/../../../.."
[[ -f .git && -d build/paired-paper/libraries ]]
src=tools/minestom/perf/counts
out=$(mktemp -d "$PWD/build/paired-probes-XXXXXX")
cp=$(find build/paired-paper/libraries -name '*.jar' | paste -sd: -)
javac -J-Djava.awt.headless=true -proc:none -cp "$cp" -d "$out/paper" "$src"/{TickLog,PaperTicks}.java
printf 'name: PairedTicks\nversion: 1\nmain: bench.PaperTicks\napi-version: 1.21.11\ndepend: [Craftov]\n' > "$out/paper/plugin.yml"
jar -J-Djava.awt.headless=true --create --date=2026-01-01T00:00:00Z --file "$out/PairedTicks.jar" -C "$out/paper" .
javac -J-Djava.awt.headless=true -proc:none -cp 'platform/minestom/build/install/craftov/lib/*' -d "$out/minestom" "$src"/{TickLog,MinestomTicks}.java
jar -J-Djava.awt.headless=true --create --date=2026-01-01T00:00:00Z --file "$out/MinestomTicks.jar" -C "$out/minestom" .
echo "$out"
