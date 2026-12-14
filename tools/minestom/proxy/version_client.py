"""Exercise a real vanilla client on the owned proxy started by run.js."""
import json
import os
import re
import shutil
import signal
import sys
import time
from pathlib import Path
from types import SimpleNamespace

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / 'tools/shots'))
import shots


def main():
    if not shots.MACOS or os.environ.get('SHOTS_JOIN'):
        raise SystemExit('Use the macOS client harness without a proxy override')
    version, name, directory, proxy_pid = sys.argv[1:]
    run = Path(directory).resolve()
    if run.parent != ROOT / 'build/proxy' or not run.name.startswith('run-'):
        raise SystemExit('Expected the isolated run directory')

    def check_proxy():
        if (shots.listener_pid(26170) != int(proxy_pid)
                or shots.process_cwd(int(proxy_pid)) != run / 'proxy'):
            raise RuntimeError('The test proxy no longer owns its listener')

    def terminate(*_):
        raise SystemExit(130)

    signal.signal(signal.SIGTERM, terminate)
    check_proxy()
    shots.VERSION = version
    shots.CACHE = ROOT / 'build/clients'
    shots.MC_DIR = shots.CACHE / 'mc'
    shots.AGENT_DIR = shots.CACHE / 'agent'
    shots.GAME_DIR = run / ('client-' + version)
    shots.OUT = run / 'shots'
    shots.OUT.mkdir(exist_ok=True)
    cfg = SimpleNamespace(port=26170, java=shutil.which('java'), size='1600x900', lang='zh_cn', gui_scale=3, name=name)
    shots.install_client()
    if version in ('26.3', '26.4'):
        import sdl
        sdl.install(shots)
    check_proxy()
    state = {}
    pid = None
    try:
        pid = shots.start_client(cfg, None, state)
        session = shots.Session(cfg, None, state['agent'])
        log = shots.GAME_DIR / 'client-console.log'

        def ready():
            data = log.read_text(errors='replace')
            if not shots.pid_alive(pid) or 'Disconnected from server' in data:
                raise RuntimeError('Client disconnected, see ' + str(log))
            result = data.rsplit('Reloading ResourceManager:', 1)[-1]
            return 'server/00000000/' in result and 'blocks.png-atlas' in result

        def verify_pack():
            check_proxy()
            if not ready() or 'Failed to load server resource pack' in log.read_text(errors='replace'):
                raise RuntimeError('Pack reload failed or rolled back')

        session.wait_until(ready, 55, 'complete server pack reload')
        time.sleep(4)
        session.key('Escape')
        time.sleep(.5)
        session.clear_chat()
        session.cmd('cv deploy')
        time.sleep(.8)
        session.park_mouse()
        verify_pack()
        session.shot('deploy-' + version)
        # Use the painted start tile, then require the client to acknowledge the new instance.
        session.mouse_to(1145, 615)
        time.sleep(.25)
        session.xdo('click', '1')
        session.wait_until(lambda: '已加入匹配 proving' in log.read_text(errors='replace'), 8, 'queue from dialog')
        session.wait_until(lambda: '行动 #' in log.read_text(errors='replace'), 15, 'enter raid')
        time.sleep(6)
        session.clear_chat()
        session.park_mouse()
        verify_pack()
        session.shot('raid-' + version)
        if version == '26.2':
            # Reproduce the missing terrain regression after restoring an existing raid, too.
            location = re.search(r'行动 #\d+ · proving · 小队 \d+', log.read_text(errors='replace')).group()
            shots.stop_pid(pid, 'net.minecraft.client')
            pid = None
            check_proxy()
            shots.GAME_DIR = run / ('client-' + version + '-rejoin')
            state = {}
            pid = shots.start_client(cfg, None, state)
            session = shots.Session(cfg, None, state['agent'])
            log = shots.GAME_DIR / 'client-console.log'
            session.wait_until(ready, 55, 'resource pack on reconnect')
            session.wait_until(lambda: location in log.read_text(errors='replace'), 12, 'same raid and squad')
            time.sleep(5)
            verify_pack()
            session.clear_chat()
            session.shot('rejoin-' + version)
        session.cmd('cv leave')
        session.wait_until(lambda: '行动结算' in log.read_text(errors='replace'), 12, 'settle raid')
        time.sleep(1)
        session.cmd('cv status')
        session.wait_until(lambda: '[CHAT] 大厅' in log.read_text(errors='replace'), 8, 'return to lobby')
        verify_pack()
        account = run / 'game/minestom-data/players' / (str(shots.offline_uuid(name)) + '.json')
        profile = json.loads(account.read_text(encoding='utf-8'))
        if profile.get('activeRaid') or len(profile['reports']) != 1:
            raise RuntimeError('Expected exactly one settled raid')
    finally:
        signal.signal(signal.SIGTERM, signal.SIG_IGN)
        signal.signal(signal.SIGINT, signal.SIG_IGN)
        if pid:
            shots.stop_pid(pid, 'net.minecraft.client')


if __name__ == '__main__':
    main()
