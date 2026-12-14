"""Exercise the first vanilla window-zero clicks after a packed stash replacement."""
import hashlib
import json
import os
from pathlib import Path
import secrets
import signal
import subprocess
import sys
import tempfile
import time
from types import SimpleNamespace

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(HERE / 'proxy'))
import mixed

PORT = 26863
mixed.CONTROL = 26864


def main():
    shots = mixed.load_shots()
    if not shots.MACOS or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise RuntimeError('Use the independent macOS worktree with no server override')
    for port in (PORT, mixed.CONTROL):
        if shots.listener_pid(port) is not None:
            raise RuntimeError(f'Port {port} is busy')
    version = '1.21.11'
    jar = mixed.GAME / 'versions' / version / f'{version}.jar'
    if hashlib.sha1(jar.read_bytes()).hexdigest() != mixed.VERSIONS[version]:
        raise RuntimeError('Expected vanilla 1.21.11')
    run = Path(tempfile.mkdtemp(prefix='carrier-client-', dir=ROOT / 'build'))
    print(run, flush=True)
    shots.MC_DIR, shots.GAME_DIR = mixed.GAME, run / 'client'
    shots.AGENT_DIR, shots.OUT = run / 'agent', run / 'shots'
    name = 'Gear' + secrets.token_hex(4)
    uid = shots.offline_uuid(name)
    profile = run / 'minestom-data' / 'players' / (uid + '.json')
    profile.parent.mkdir(parents=True)
    old = dict(id='rig_1', amount=1, uid='old-rig')
    new = dict(id='rig_1', amount=1, uid='new-rig')
    first = dict(id='tape', amount=1, uid='old-tape')
    second = dict(id='tape', amount=1, uid='new-tape')
    pack = dict(id='pack_1', amount=1, uid='pack')
    cell = dict(id='battery', amount=1, uid='battery')
    profile.write_text(json.dumps(dict(uuid=uid, name=name, receivedStarter=True, tutorialDone=True,
                                       briefed=True, level=8, money=70000, stash=[dict(new, contents=[second])],
                                       loadout={37: old, 9: first, 36: pack, 18: cell})))
    wrapper = run / 'local-java'
    policy = f'(version 1)(allow default)(deny network-outbound (remote ip "*:*"))(allow network-outbound (remote ip "localhost:{PORT}"))'
    wrapper.write_text(f"#!/bin/sh\nexec /usr/bin/sandbox-exec -p '{policy}' /usr/bin/java \"$@\"\n")
    wrapper.chmod(0o700)
    cfg = SimpleNamespace(java=str(wrapper), name=name, size='1280x960', lang='en_us', port=PORT,
                          gui_scale=4, managed_group=True)
    log = run / 'server.log'
    launcher = ROOT / 'platform/minestom/build/install/craftov/bin/craftov'
    with log.open('wb') as out:
        server = subprocess.Popen([launcher], cwd=run, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT,
                                  env=dict(PATH=os.environ['PATH'], HOME=str(run), TMPDIR=str(run), LANG='en_US.UTF-8',
                                           JAVA_OPTS='-Djava.awt.headless=true', CRAFTOV_PORT=str(PORT), CRAFTOV_AUTH='local',
                                           CRAFTOV_CONTENT=str(ROOT / 'build/world-content')))
    state = {}
    try:
        for _ in range(300):
            if server.poll() is not None:
                raise RuntimeError(f'Server exited, see {log}')
            if f'127.0.0.1:{PORT} maps=' in log.read_text(errors='replace'):
                break
            time.sleep(.1)
        if shots.listener_pid(PORT) != server.pid or shots.process_cwd(server.pid) != run:
            raise RuntimeError('Unexpected listener')
        mixed.launch_glfw(shots, cfg, state)
        session = shots.Session(cfg, None, state['agent'])
        client_log = shots.GAME_DIR / 'client-console.log'
        session.wait_until(lambda: '独立测试档案' in client_log.read_text(errors='replace'), 60, 'offline lobby')
        time.sleep(2)
        assert session.gui_scale() == 4
        session.cmd('cv stash')
        time.sleep(1)
        session.click_slot(9, 6, button=3)
        saved = lambda: json.loads(profile.read_text())
        session.wait_until(lambda: saved()['loadout']['37'] == new, 5, 'same-icon rig swap')
        session.key('Escape', 'e')
        time.sleep(.5)
        for slot, row in [('37', 2), ('36', 3)]:
            # InventoryScreen is 176 x 166 GUI pixels. Use just one physical Shift click per slot.
            session.mouse_to(4 * (72 + 16), 4 * (37 + 16 + 18 * row))
            time.sleep(.2)
            session.down('Shift_L')
            try:
                session.xdo('click', '1')
            finally:
                session.up('Shift_L')
            time.sleep(.7)
            if slot in saved()['loadout']:
                session.shot('failed-' + slot)
                raise RuntimeError(f'First Shift click on {slot} failed')
            print('PASS single vanilla Shift click on slot', slot, flush=True)
        assert saved()['loadout'] == {}
        assert saved()['stash'] == [dict(old, contents=[first]), dict(new, contents=[second]), dict(pack, contents=[cell])]
    finally:
        mixed.stop_child(state.get('child'))
        if server.poll() is None:
            try:
                server.stdin.write(b'stop\n')
                server.stdin.flush()
                server.wait(timeout=15)
            finally:
                mixed.stop_child(server)
    assert server.returncode == 0
    print('PASS vanilla same-icon swap and both nested deposits')


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    main()
