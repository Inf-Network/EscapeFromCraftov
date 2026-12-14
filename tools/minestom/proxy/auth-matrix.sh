#!/usr/bin/env bash
# A fresh proxy, database and home directory for every client. Never overlap the local listeners.
set -euo pipefail
cd "$(dirname "$0")/../../.."
for version in 1.21.11 26.1 26.1.1 26.1.2 26.2 26.3 26.4; do
  printf 'BEGIN %s\n' "$version"
  node tools/minestom/proxy/social.js "--auth-solo=$version"
  printf 'END %s\n' "$version"
done
