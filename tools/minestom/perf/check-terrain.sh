#!/usr/bin/env bash
# Load the original and candidate code in one JVM so registry IDs and map ordering agree.
set -euo pipefail
cd "$(dirname "$0")/../../.."
lib=platform/minestom/build/install/craftov/lib
work=build/check-terrain
mkdir -p "$work"
source=platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/world/Terrain.java
git show "83ac7e534:$source" | sed 's/Terrain/BaselineTerrain/g' > "$work/BaselineTerrain.java"
javac -cp "$lib/*" -d "$work" "$work/BaselineTerrain.java" tools/minestom/perf/TerrainCheck.java
java -Djava.awt.headless=true -cp "$work:$lib/*" \
    net.infnetwork.snowball.craftov.minestom.world.TerrainCheck build/world-content/templates
