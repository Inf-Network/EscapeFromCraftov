"""Exercise the compact raid bag on a disposable 1.21.11 vanilla or INF client."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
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

PORT, PACK = 27071, 27072
mixed.CONTROL = 27073


def check_phase(log, expected):
    from inf_fixture import verify_trace
    trace = log.read_text(errors='replace')
    verify_trace(trace, expected[-1])
    states = re.findall(r'^\d{2}:\d{2}:\d{2}\.\d{3} \[Render thread/DEBUG\] Received craftov:state \d+ -> ([A-Z]+)$',
                        trace, re.M)
    if states != expected:
        raise RuntimeError(f'Unexpected INF phases {states}, expected {expected}')
    print('PASS INF handshake, HUD and phases', ' -> '.join(states), flush=True)


def main(plain, cache, inf):
    mixed.GAME = cache.resolve(strict=True)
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
    mode = ('inf-' if inf else 'vanilla-') + ('plain' if plain else 'packed')
    run = Path(tempfile.mkdtemp(prefix=f'bag-{mode}-', dir=ROOT / 'build'))
    print(run, flush=True)
    shots.MC_DIR, shots.GAME_DIR = mixed.GAME, run / 'client'
    shots.AGENT_DIR, shots.OUT = run / 'agent', run / 'shots'
    name = 'Bag' + secrets.token_hex(4)
    uid = shots.offline_uuid(name)
    profile = run / 'minestom-data' / 'players' / (uid + '.json')
    profile.parent.mkdir(parents=True)
    tape = dict(id='tape', amount=2)
    loadout = {3: tape, 9: dict(id='screws', amount=2), 10: dict(id='screws', amount=3),
               36: dict(id='pack_1', amount=1), 37: dict(id='rig_1', amount=1),
               38: dict(id='armor_2', amount=1, dura=28), 39: dict(id='helmet_2', amount=1, dura=18)}
    profile.write_text(json.dumps(dict(uuid=uid, name=name, receivedStarter=True, tutorialDone=True,
                                      briefed=True, level=8, money=75000, stash=[], mailbox=[],
                                      secure=[], loadout=loadout)))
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
                                           CRAFTOV_CONTENT=str(ROOT / 'build/world-content'), CRAFTOV_WAIT_SECONDS='1', **pack))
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
        mixed.launch_glfw(shots, cfg, state, fabric=inf)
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
                if tag in ('bag', 'secure', 'returned'):
                    rgb = image.convert('RGB')
                    edges = [y for y in range(720) if rgb.getpixel((640, y)) == (0, 0, 0)]
                    print('frame edges', edges[:5], edges[-5:], flush=True)
                    assert edges[:4] == [24, 25, 26, 27] and edges[-4:] == [684, 685, 686, 687]
                    assert (edges[-1] - edges[0] + 1) // 4 == 166

        def saved():
            return json.loads(profile.read_text())

        def expect(text):
            session.wait_until(lambda: text in client_log.read_text(errors='replace'), 25, text)

        def lower(column, y):
            session.mouse_to((88 + column * 18) * 4, (6 + y) * 4)
            time.sleep(.22)
            session.xdo('click', '1')
            time.sleep(.6)

        if inf:
            check_phase(client_log, ['LOBBY'])
        else:
            session.cmd('cv menu compact')
            time.sleep(.9)
            session.key('Escape')
            time.sleep(.45)
        session.cmd('cv queue proving NORMAL')
        expect('行动 #')
        time.sleep(3)
        session.clear_chat()
        active = saved()
        departure = active['deployment']
        assert active['activeRaid'] == departure['raid'] and not active['reports']
        if inf:
            # Never select a layout or fall back to a command in the automatic run.
            check_phase(client_log, ['LOBBY', 'QUEUE', 'RAID'])
            session.key('b')
        else:
            session.cmd('cv bag')
        time.sleep(1)
        capture('bag')
        capture('worn', 1)
        click(1)
        click(14)
        capture('load', 22)
        click(18)
        expect('已整理胸挂与背包')
        capture('tidy')
        lower(0, 110)  # First unlocked pack cell, containing the merged stack.
        lower(3, 150)  # Fourth hotbar slot.
        capture('protected', 22)
        click(24)
        capture('secure')
        click(22)
        capture('returned')
        returned = saved()
        assert returned['deployment'] == departure and returned['activeRaid'] == active['activeRaid']
        if inf:
            check_phase(client_log, ['LOBBY', 'QUEUE', 'RAID'])
        session.key('Escape')
        time.sleep(.45)
        session.cmd('cv leave confirm')
        expect('行动结算')
        if inf:
            check_phase(client_log, ['LOBBY', 'QUEUE', 'RAID', 'LOBBY'])
            if (shots.GAME_DIR / 'inf-event').exists():
                raise RuntimeError('Unexpected device enrollment on an ordinary server')
        if plain and 'status=SUCCESSFULLY_LOADED' in log.read_text(errors='replace'):
            raise RuntimeError('A resource pack was loaded in the fallback run')
        final = saved()
        assert not final.get('activeRaid') and not final.get('deployment')
        assert final['secure'] == [dict(id='screws', amount=5), tape], final['secure']
        assert not final['loadout'] and not final['mailbox'] and not final['stash']
        assert len(final['reports']) == 1 and final['money'] == 75000
        assert final['reports'][0]['map'] == '试验场' and '放弃' in final['reports'][0]['outcome']
        assert final['stats']['raids'] == 1 and final['stats'].get('extracts', 0) == 0
        print('PASS unchanged deployment, one abandonment, secure screws x5 and tape x2, balance 75000', flush=True)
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
    shutil.rmtree(shots.GAME_DIR / 'downloads', ignore_errors=True)
    print('PASS compact raid bag', mode, shots.OUT)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    parser = argparse.ArgumentParser()
    parser.add_argument('--plain', action='store_true')
    parser.add_argument('--inf', action='store_true', help='Use the INF B shortcut and automatic layout')
    parser.add_argument('--mc-dir', type=Path, default=mixed.GAME)
    args = parser.parse_args()
    main(args.plain, args.mc_dir, args.inf)
