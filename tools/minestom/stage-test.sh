#!/usr/bin/env bash
# Upload a new, uniquely named release. No running server, proxy or current link is changed.
set -euo pipefail
cd "$(dirname "$0")/../.."
pack=build/minestom/pack/craftov.zip
content=build/world-content
[[ -s $content/maps/proving.yml && -s $pack ]] || { echo '缺少试验场或资源包。' >&2; exit 1; }
# Older three-map bundles still work. Never upload just half of a new course.
training=$content/templates/craftov_tpl_training
if [[ -e $content/maps/training.yml || -e $training ]]; then
  regions=("$training"/region/r.*.*.mca)
  [[ -s $content/maps/training.yml && -s ${regions[0]} ]] || { echo '训练场地图或区域文件不完整。' >&2; exit 1; }
fi
if [[ ${1:-} == --check-only ]]; then echo '本地地图与资源包检查通过。'; exit 0; fi
[[ $# == 0 ]] || { echo '用法：stage-test.sh [--check-only]' >&2; exit 1; }
release=$(git rev-parse --short=12 HEAD)
if [[ -n $(git status --porcelain --untracked-files=no) ]]; then
  echo '请先提交或构建干净版本。' >&2
  exit 1
fi
./gradlew --quiet :platform:minestom:installDist
remote="minecraft/craftov-test/releases/$release"
ssh inf "set -eu; mkdir -p minecraft/craftov-test/releases; mkdir '$remote'"
rsync -a platform/minestom/build/install/craftov/ "inf:$remote/"
rsync -a build/world-content/ "inf:$remote/content/"
rsync -a "$pack" distribution/minestom/{server.properties,start.sh} "inf:$remote/"
sha=$(shasum -a 256 "$pack" | cut -d ' ' -f1)
ssh inf "cd '$remote' && printf '%s  craftov.zip\\n' '$sha' | sha256sum --check - && test -x bin/craftov && test -s content/maps/proving.yml"
echo "已上传 craftov-test/releases/${release}，尚未切换版本。"
