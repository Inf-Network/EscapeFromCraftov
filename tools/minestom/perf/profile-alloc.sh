#!/usr/bin/env bash
# Run from the checkout. Only synthetic data under a fresh build directory is opened.
set -euo pipefail
cd "$(dirname "$0")/../../.."
base=536858971dbcc202c14f73a57491a0ca0d902204
cache=${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1
gson=("$cache"/com.google.code.gson/gson/2.13.2/*/gson-2.13.2.jar)
annotations=("$cache"/org.jspecify/jspecify/1.0.0/*/jspecify-1.0.0.jar)
[[ -f "$gson" && -f "$annotations" ]] || { echo 'Missing cached Gson or JSpecify' >&2; exit 1; }
mkdir -p build
work=$(mktemp -d "$PWD/build/profile-alloc-XXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir "$work/before"
git archive "$base" core/src/main/java storage/src/main/java | tar -xf - -C "$work/before"
for version in before after; do
  source=.
  if [[ $version == before ]]; then source="$work/before"; fi
  mkdir "$work/$version-classes"
  javac -J-Djava.awt.headless=true --release 21 -proc:none -encoding UTF-8 -cp "$gson:$annotations" \
    -d "$work/$version-classes" -sourcepath "$source/core/src/main/java:$source/storage/src/main/java" \
    tools/minestom/perf/ProfileAllocation.java
done
cd "$work"
for version in before after; do
  java -Djava.awt.headless=true -Xmx128m -cp "$version-classes:$gson:$annotations" \
    net.infnetwork.snowball.craftov.storage.ProfileAllocation corpus > "$version.txt"
done
cmp before.txt after.txt
awk '/^rejected$/ {bad++} END {print NR " corpus cases matched, " bad " rejected"}' after.txt >&2
echo 'pair,case,pass,ops,checkpoints,sha256,beforeBytes,afterBytes'
for pair in 1 2; do
  order=(before after)
  if [[ $pair == 2 ]]; then order=(after before); fi
  for version in "${order[@]}"; do
    java -Djava.awt.headless=true -Xms256m -Xmx256m -cp "$version-classes:$gson:$annotations" \
      net.infnetwork.snowball.craftov.storage.ProfileAllocation > "$version.csv"
  done
  paste -d, before.csv after.csv | awk -F, -v pair="$pair" '
    BEGIN {OFS=","}
    NF!=12 || $1!=$7 || $2!=$8 || $3!=$9 || $5!=$11 || $6!=$12 {exit 1}
    {print pair,$1,$2,$3,$5,$6,$4,$10}
    END {if (NR!=20) exit 1}'
done
