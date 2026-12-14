#!/bin/bash
# Optional first bootstrap only. Stopped, unused seeds are reused without setup.
set -euo pipefail
cd "$(dirname "$0")/../../.."
[[ -f .git && ! -L build && -f build/libs/Craftov-1.0.0.jar ]]
export RUN_DIR="$PWD/build/paired-paper"
[[ ! -e "$RUN_DIR" ]] || { echo 'Seed already exists. Refusing to overwrite.' >&2; exit 1; }
[[ ${1:-} == --bootstrap ]] || { echo 'Fresh setup downloads dependencies. Pass --bootstrap to run.' >&2; exit 1; }
if lsof -nP -a -iTCP:26434,26435 -sTCP:LISTEN; then exit 1; fi
mkdir "$RUN_DIR"
# Keep setup's downloads in this worktree's disposable build tree.
bash -c "$(sed -e 's|^CACHE=.*|CACHE="$RUN/build-cache"|' -e 's/curl -fsSL /curl --connect-timeout 12 --max-time 90 -fsSL /g' server/setup.sh)" "$PWD/server/setup.sh" --local --port 26434
cd "$RUN_DIR"
grep -q '^server-port=26434$' server.properties
sed -i '' -e 's/^view-distance=.*/view-distance=6/' -e 's/^simulation-distance=.*/simulation-distance=6/' server.properties
printf '\nserver-ip=127.0.0.1\nwhite-list=true\nenable-rcon=false\nenable-query=false\npause-when-empty-seconds=-1\n' >> server.properties
mkdir -p plugins/Craftov
unzip -p plugins/Craftov.jar config.yml | sed -e '/^test:$/,/^[^ ]/{s/^  enabled: false/  enabled: true/;}' -e 's/^  wait-seconds: 30/  wait-seconds: 3/' > plugins/Craftov/config.yml
# No players. Finish all map/pack generation before stopping the bootstrap JVM.
python3 - <<'PY'
from pathlib import Path
import subprocess, time
with Path('bootstrap.log').open('w') as log:
    host = subprocess.Popen(['java', '-Djava.awt.headless=true', '-Xms512m', '-Xmx4096m', '-XX:+UseG1GC',
                             '-Dterminal.jline=false', '-Dterminal.ansi=false', '-jar', 'paper.jar', '--nogui',
                             '--port', '26434'], stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT)
    try:
        for _ in range(240):
            if host.poll() is not None:
                raise SystemExit('Bootstrap exited. Inspect bootstrap.log')
            data = Path('bootstrap.log').read_text(errors='replace')
            if 'Done (' in data and 'Craftov enabled:' in data and '资源包上传成功' in data:
                time.sleep(10)
                break
            time.sleep(1)
        else:
            raise SystemExit('Bootstrap timed out. Inspect bootstrap.log')
    finally:
        if host.poll() is None:
            try:
                host.communicate(b'stop\n', timeout=90)
            except subprocess.TimeoutExpired:
                host.kill()
                host.wait()
    if host.returncode or not Path('plugins/CraftEngine/generated/resource_pack.zip').is_file():
        raise SystemExit('Incomplete Paper seed')
PY
