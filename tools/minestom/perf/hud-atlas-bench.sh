#!/usr/bin/env bash
# Compile once against the baseline. Each JVM sees only its own distribution.
# --verify compares packet bytes only. --smoke adds one short timing pass.
# --bench measures seven samples per case. --steady increases warmup eightfold.
set -euo pipefail
if [[ $# != 3 || ! $1 =~ ^--(verify|smoke|bench|steady)$ ]]; then
  echo "Usage: $0 --verify|--smoke|--bench|--steady BEFORE_LIB AFTER_LIB" >&2
  exit 2
fi
mode=$1
for lib in "$2" "$3"; do
  [[ -f "$lib/minestom.jar" && -f "$lib/core.jar" ]] || { echo "Missing distribution in $lib" >&2; exit 2; }
done
before=$(cd "$2" && pwd -P)
after=$(cd "$3" && pwd -P)
here=$(cd "$(dirname "$0")" && pwd -P)
work=$(mktemp -d "$here/.hud-bench.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
cd "$work"
unset CRAFTOV_GAME_CONFIG CLASSPATH
export TMPDIR="$work"
javac -J-XX:ActiveProcessorCount=1 -J-XX:-UsePerfData -J-Djava.awt.headless=true \
  -encoding UTF-8 -proc:none -implicit:none -cp "$before/*" -d . "$here/HudAtlasBench.java"
flags=(-Djava.awt.headless=true -XX:-UsePerfData -XX:ActiveProcessorCount=1 -XX:+UseSerialGC
       -Xms128m -Xmx128m --enable-native-access=ALL-UNNAMED)
if [[ $mode == --smoke || $mode == --verify ]]; then flags+=(-XX:TieredStopAtLevel=1); fi
for version in before after; do
  lib=${!version}
  echo "$version $lib" >&2
  java "${flags[@]}" -cp ".:$lib/*" net.infnetwork.snowball.craftov.minestom.hud.HudAtlasBench \
    "$version" baseline.bin "$mode" > "$version.csv"
done
# A failed comparison never publishes timing rows for an incompatible build.
if [[ $mode != --verify ]]; then
  echo 'version,scene,stage,sample,frames,bytes_per_frame,ns_per_frame,cpu_ns_per_frame'
  cat before.csv after.csv
fi
