#!/usr/bin/env bash
# Upload a new, uniquely named release. No running server, proxy or current link is changed.
set -euo pipefail
cd "$(dirname "$0")/../.."
release=$(git rev-parse --short=12 HEAD)
if [[ -n $(git status --porcelain --untracked-files=no) ]]; then
  echo '请先提交或构建干净版本。' >&2
  exit 1
fi
./gradlew --quiet :platform:minestom:installDist
pack=build/minestom/pack/craftov.zip
[[ -s build/world-content/maps/proving.yml && -s $pack ]]
remote="minecraft/craftov-test/releases/$release"
ssh inf "set -eu; mkdir -p minecraft/craftov-test/releases; mkdir '$remote'"
rsync -a platform/minestom/build/install/craftov/ "inf:$remote/"
rsync -a build/world-content/ "inf:$remote/content/"
rsync -a "$pack" distribution/minestom/{server.properties,start.sh} "inf:$remote/"
sha=$(shasum -a 256 "$pack" | cut -d ' ' -f1)
ssh inf "cd '$remote' && printf '%s  craftov.zip\\n' '$sha' | sha256sum --check - && test -x bin/craftov && test -s content/maps/proving.yml"
echo "已上传 craftov-test/releases/${release}，尚未切换版本。"
