#!/usr/bin/env bash
# Upload a new, uniquely named release. No running server, proxy or current link is changed.
set -euo pipefail
cd "$(dirname "$0")/../.."
pack=build/minestom/pack/craftov.zip
content=build/world-content
check_content() {
  local content=$1 pack=$2 training="$1/templates/craftov_tpl_training"
  local regions
  [[ -f $content/maps/proving.yml && -s $content/maps/proving.yml && -f $pack && -s $pack ]] || {
    echo '缺少试验场或资源包。' >&2; exit 1;
  }
  # Older three-map bundles still work. Never upload just half of a new course.
  if [[ -e $content/maps/training.yml || -e $training ]]; then
    regions=("$training"/region/r.*.*.mca)
    [[ -f $content/maps/training.yml && -s $content/maps/training.yml && -f ${regions[0]} && -s ${regions[0]} ]] || {
      echo '训练场地图或区域文件不完整。' >&2; exit 1;
    }
  fi
}
check_content "$content" "$pack"
if [[ ${1:-} == --check-only ]]; then echo '本地地图与资源包检查通过。'; exit 0; fi
[[ $# == 0 ]] || { echo '用法：stage-test.sh [--check-only]' >&2; exit 1; }
release=$(git rev-parse --short=12 HEAD)
if [[ -n $(git status --porcelain --untracked-files=no) ]]; then
  echo '请先提交或构建干净版本。' >&2
  exit 1
fi
./gradlew --quiet :platform:minestom:installDist

# Freeze all three inputs before comparing their content with the last live release.
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
stage="$tmp/release"
cp -Rp platform/minestom/build/install/craftov "$stage"
cp -Rp "$content" "$stage/content"
cp -Pp "$pack" distribution/minestom/{server.properties,start.sh} "$stage/"
(
  cd "$stage"
  check_content content craftov.zip
  [[ -x bin/craftov && -s bin/craftov && -x start.sh && -s start.sh && -s lib/minestom.jar ]]
  if [[ -n $(find . ! -type f ! -type d -print -quit) ]]; then
    echo '发行目录只能包含普通文件和目录。' >&2
    exit 1
  fi
  find . -type f -print0 | xargs -0 shasum -a 256
) > "$tmp/checksums"
count=$(wc -l < "$tmp/checksums" | tr -d ' ')

root=minecraft/craftov-test
remote="$root/releases/$release"
previous=$(ssh inf "set -eu; mkdir -p '$root/releases'; mkdir '$remote'; readlink '$root/current' || true")
# Pin the reference directory even if current changes. Copies must not share inodes
# with the live server. Checksums also catch same-size changes within one second.
options=(-ac --stats)
if [[ $previous =~ ^releases/([a-f0-9]{12,40})$ ]]; then
  options+=("--copy-dest=../${BASH_REMATCH[1]}")
fi
rsync "${options[@]}" "$stage/" "inf:$remote/"
ssh inf "set -eu; cd '$remote'
  test -x bin/craftov && test -x start.sh || exit 1
  test -s content/maps/proving.yml && test -s craftov.zip && test -s lib/minestom.jar || exit 1
  test -z \"\$(find . ! -type f ! -type d -print -quit)\"
  test \"\$(find . -type f | wc -l)\" -eq '$count'
  sha256sum --check --quiet -" < "$tmp/checksums"
echo "已上传 craftov-test/releases/${release}，${count} 个文件校验通过，尚未切换版本。"
