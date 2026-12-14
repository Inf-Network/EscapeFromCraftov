#!/usr/bin/env bash
# Load the original and candidate code in one JVM so registry IDs and map ordering agree.
set -euo pipefail
cd "$(dirname "$0")/../../.."
lib=platform/minestom/build/install/craftov/lib
work=build/check-terrain
# A previous installDist may still contain the baseline or a different checkout's build.
./gradlew --offline --rerun-tasks :platform:minestom:installDist
mkdir -p "$work"
source=platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/world/Terrain.java
git show "83ac7e534:$source" | sed 's/Terrain/BaselineTerrain/g' > "$work/BaselineTerrain.java"
# Resolve production classes from the new installation, never from the checker output.
cp="$lib/minestom.jar:$lib/*:$work"
javac -cp "$cp" -d "$work" "$work/BaselineTerrain.java" tools/minestom/perf/TerrainCheck.java
java -Djava.awt.headless=true -cp "$cp" \
    net.infnetwork.snowball.craftov.minestom.world.TerrainCheck build/world-content
