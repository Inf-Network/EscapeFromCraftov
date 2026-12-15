"""Click through mailbox and secure storage at 320 by 180 on vanilla 1.21.11."""
import argparse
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
from PIL import Image

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(HERE / 'proxy'))
import mixed

PORT, PACK = 27025, 27026
mixed.CONTROL = 27027


def main(plain):
    shots = mixed.load_shots()
    if not shots.MACOS or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise RuntimeError('Use the independent macOS worktree with no server override')
    for port in (PORT, PACK, mixed.CONTROL):
        if shots.listener_pid(port) is not None:
            raise RuntimeError(f'Port {port} is busy')
    version = '1.21.11'
    jar = mixed.GAME / 'versions' / version / f'{version}.jar'
    if hashlib.sha1(jar.read_bytes()).hexdigest() != mixed.VERSIONS[version]:
        raise RuntimeError('Expected vanilla 1.21.11')
    run = Path(tempfile.mkdtemp(prefix='cargo-plain-' if plain else 'cargo-packed-', dir=ROOT / 'build'))
    print(run, flush=True)
    shots.MC_DIR, shots.GAME_DIR = mixed.GAME, run / 'client'
    shots.AGENT_DIR, shots.OUT = run / 'agent', run / 'shots'
    name = 'Cargo' + secrets.token_hex(4)
    uid = shots.offline_uuid(name)
    profile = run / 'minestom-data' / 'players' / (uid + '.json')
    profile.parent.mkdir(parents=True)
    parcels = [dict(id='screws', amount=1, uid=f'parcel-{i}', future=dict(serial=i)) for i in range(13)]
    tape = dict(id='tape', amount=2)
    protected = [dict(id='battery', amount=1)]
    profile.write_text(json.dumps(dict(uuid=uid, name=name, receivedStarter=True, tutorialDone=True,
                                      briefed=True, level=8, money=75000, stash=[], mailbox=parcels,
                                      secure=protected, loadout={'3': tape})))
    shots.OPTIONS['forceUnicodeFont'] = 'true'
    wrapper = run / 'local-java'
    policy = f'(version 1)(allow default)(deny network-outbound (remote ip "*:*"))(allow network-outbound (remote ip "localhost:{PORT}") (remote ip "localhost:{PACK}"))'
    wrapper.write_text(f"#!/bin/sh\nexec /usr/bin/sandbox-exec -p '{policy}' /usr/bin/java \"$@\"\n")
    wrapper.chmod(0o700)
    height = 720
    cfg = SimpleNamespace(java=str(wrapper), name=name, size=f'1280x{height}', lang='zh_cn', port=PORT,
                          gui_scale=0, managed_group=True)
    log = run / 'server.log'
    launcher = ROOT / 'platform/minestom/build/install/craftov/bin/craftov'
    pack = {} if plain else dict(CRAFTOV_PACK_FILE=str(ROOT / 'build/minestom/pack/craftov.zip'),
                                 CRAFTOV_PACK_PORT=str(PACK))
    with log.open('wb') as out:
        server = subprocess.Popen([launcher], cwd=run, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT,
                                  env=dict(PATH=os.environ['PATH'], HOME=str(run), TMPDIR=str(run), LANG='en_US.UTF-8',
                                           JAVA_OPTS='-Djava.awt.headless=true', CRAFTOV_PORT=str(PORT), CRAFTOV_AUTH='local',
                                           CRAFTOV_CONTENT=str(ROOT / 'build/world-content'), **pack))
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
        if not plain:
            session.wait_until(lambda: 'status=SUCCESSFULLY_LOADED' in log.read_text(), 60, 'pack accepted')
        time.sleep(11)  # Let the first-join chat warning clear the header.
        session.clear_chat()

        def aim(slot, rows=3):
            top = 6 if rows == 3 else -21
            session.mouse_to((88 + slot % 9 * 18) * 4, (top + 26 + slot // 9 * 18) * 4)
            time.sleep(.22)

        def click(slot, rows=3):
            aim(slot, rows)
            session.xdo('click', '1')
            time.sleep(.5)

        def capture(tag, hover=None, rows=3):
            if hover is None:
                session.park_mouse()
            else:
                aim(hover, rows)
            time.sleep(.3)
            path = session.shot(tag)
            with Image.open(path) as image:
                assert image.size == (1280, height)
                # First and last pixels of the central column of the shulker frame.
                if tag in ('mailbox', 'secure'):
                    rgb = image.convert('RGB')
                    edges = [y for y in range(720) if rgb.getpixel((640, y)) == (0, 0, 0)]
                    print('frame edges', edges[:5], edges[-5:], flush=True)
                    assert edges[:4] == [24, 25, 26, 27] and edges[-4:] == [684, 685, 686, 687]
                    assert (edges[-1] - edges[0] + 1) // 4 == 166

        def saved():
            return json.loads(profile.read_text())

        session.cmd('cv menu compact')
        time.sleep(1)
        capture('terminal', 1)
        click(1)
        capture('stash-mail', 23)
        click(23)
        capture('mailbox')
        click(26)
        capture('mailbox-last', 0)
        click(0)
        session.wait_until(lambda: saved()['stash'] == parcels[-1:], 5, 'single claim from page two')
        assert saved()['mailbox'] == parcels[:-1]
        capture('mailbox-bulk', 21)
        click(21)
        session.wait_until(lambda: saved()['mailbox'] == [], 5, 'bulk claim')
        assert saved()['stash'] == parcels[-1:] + parcels[:-1]
        capture('mailbox-return', 22)
        click(22)
        capture('stash-secure', 24)
        click(24)
        capture('secure')
        # Fourth hotbar slot beneath the shulker container.
        session.mouse_to((88 + 3 * 18) * 4, (6 + 142 + 8) * 4)
        time.sleep(.25)
        session.xdo('click', '1')
        session.wait_until(lambda: saved()['secure'] == protected + [tape], 5, 'hotbar to secure')
        assert saved()['loadout'] == {}
        capture('secure-capacity', 24)
        click(1)
        session.wait_until(lambda: saved()['secure'] == protected, 5, 'take back the same stack')
        assert saved()['loadout'] == {'3': tape}
        capture('secure-return', 22)
        click(22)
        capture('stash-back', 22)
        click(23)
        capture('mailbox-empty', 21)
        click(22)
        click(8)
        capture('standard', 25, 6)
        assert saved()['stash'] == parcels[-1:] + parcels[:-1]
        assert saved()['mailbox'] == [] and saved()['money'] == 75000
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
    print('PASS short mailbox and secure storage', 'plain' if plain else 'packed', shots.OUT)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    parser = argparse.ArgumentParser()
    parser.add_argument('--plain', action='store_true')
    main(parser.parse_args().plain)
