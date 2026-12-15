#!/usr/bin/env bash
# Pass the candidate TickPacer.java and a directory of matching runtime JARs.
set -euo pipefail
[[ $# == 2 && -f $1 && -d $2 ]] || { echo 'Usage: linux-pacing.sh TickPacer.java lib' >&2; exit 2; }
[[ $(uname -s) == Linux ]] || { echo 'Linux only' >&2; exit 2; }
source_file=$(realpath -- "$1")
lib=$(realpath -- "$2")
probe=$(realpath -- "$(dirname "$0")/LinuxPacing.java")
umask 077
run=$(mktemp -d)
trap 'rm -rf -- "$run"' EXIT
cd "$run"
export HOME="$run"
java -version 2>&1 | head -n 1
sha256sum "$source_file" "$probe" | awk '{print $1}'
javac -J-Djava.awt.headless=true -proc:none -cp "$lib/*" -d . "$source_file" "$probe"
for mode in default paced paced stock stock paced; do
    flags=()
    case "$mode" in
      paced) flags=(-Dcraftov.paced-tick-scheduler=true);;
      stock) flags=(-Dcraftov.paced-tick-scheduler=true -Dcraftov.stock-tick-scheduler=true);;
    esac
    echo "RUN $mode"
    timeout 80s java -Djava.awt.headless=true -Duser.home="$run" -Djava.io.tmpdir="$run" \
      -XX:ActiveProcessorCount=2 -Xms64m -Xmx256m -XX:+UseG1GC "${flags[@]}" \
      -cp "$run:$lib/*" net.infnetwork.snowball.craftov.minestom.LinuxPacing >run.log 2>&1 || { tail -15 run.log; exit 1; }
    expected=stock
    if [[ $mode == paced ]]; then expected=paced; fi
    grep -Fx "Craftov tick scheduler=$expected tps=20" run.log
    grep '^SAMPLE intervals=600 ' run.log
    if grep -qE 'ERROR|Exception' run.log; then echo 'Server error during pacing test' >&2; exit 1; fi
done
