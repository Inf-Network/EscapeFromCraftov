#!/usr/bin/env bash
# Use a fresh probe directory and the same JDK for both readers.
set -euo pipefail
cd "$(dirname "$0")/../../.."
lib=platform/minestom/build/install/craftov/lib
[[ -f .git && -f "$lib/minestom.jar" && -d build/world-content/templates ]]
work=$(mktemp -d "$PWD/build/region-alloc-XXXXXX")
trap 'rm -rf "$work"' EXIT
source=platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/world/RegionTags.java
git show "e917b50ee:$source" | sed 's/RegionTags/PreviousRegionTags/g' > "$work/PreviousRegionTags.java"
cp="$work:$lib/*"
javac -proc:none -cp "$cp" -d "$work" "$work/PreviousRegionTags.java" "$source" tools/minestom/perf/RegionAllocation.java
java -Djava.awt.headless=true -Xms256m -Xmx1536m -cp "$cp" \
  net.infnetwork.snowball.craftov.minestom.world.RegionAllocation build/world-content
