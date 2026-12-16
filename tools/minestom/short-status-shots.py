"""Exercise the live condition dialog on a disposable 1.21.11 vanilla client."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import secrets
import shutil
import signal
import subprocess
import sys
import tempfile
import time
from types import SimpleNamespace
from uuid import uuid4
from PIL import Image

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(HERE / 'proxy'))
import mixed

PORT, PACK = 27141, 27142
mixed.CONTROL = 27143


def main(plain, cache, height):
    if not __debug__:
        raise RuntimeError('Run with Python assertions enabled')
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
    mode = f'{height}-' + ('plain' if plain else 'packed')
    run = Path(tempfile.mkdtemp(prefix=f'condition-{mode}-', dir=ROOT / 'build'))
    print(run, flush=True)
    shots.MC_DIR, shots.GAME_DIR = mixed.GAME, run / 'client'
    shots.AGENT_DIR, shots.OUT = run / 'agent', run / 'shots'
    name = 'Cond' + secrets.token_hex(4)
    uid = shots.offline_uuid(name)
    profile = run / 'minestom-data' / 'players' / (uid + '.json')
    profile.parent.mkdir(parents=True)
    # One deliberately used stack starts a live countdown. The other twelve fill four pages.
    loadout = {3: dict(id='painkiller', amount=1), 4: dict(id='bandage', amount=2), 5: dict(id='splint', amount=2),
               9: dict(id='medkit_s', amount=1, dura=77), 10: dict(id='bandage', amount=1),
               11: dict(id='bandage', amount=1), 12: dict(id='bandage', amount=2),
               18: dict(id='bandage', amount=2), 19: dict(id='bandage', amount=1),
               20: dict(id='bandage', amount=2), 21: dict(id='bandage', amount=1),
               22: dict(id='splint', amount=2), 23: dict(id='adrenaline', amount=1),
               36: dict(id='pack_1', amount=1), 37: dict(id='rig_1', amount=1)}
    for slot in (9, 23, 36, 37):
        loadout[slot]['uid'] = str(uuid4())
    profile.write_text(json.dumps(dict(uuid=uid, name=name, receivedStarter=True, tutorialDone=True,
                                      briefed=True, level=8, money=75000, stash=[], mailbox=[],
                                      secure=[], loadout=loadout)))
    shots.OPTIONS['forceUnicodeFont'] = 'true' if height == 720 else 'false'
    wrapper = run / 'local-java'
    policy = f'(version 1)(allow default)(deny network-outbound (remote ip "*:*"))(allow network-outbound (remote ip "localhost:{PORT}") (remote ip "localhost:{PACK}"))'
    wrapper.write_text(f"#!/bin/sh\nexec /usr/bin/sandbox-exec -p '{policy}' /usr/bin/java \"$@\"\n")
    wrapper.chmod(0o700)
    cfg = SimpleNamespace(java=str(wrapper), name=name, size=f'1280x{height}', lang='zh_cn', port=PORT,
                          gui_scale=0 if height == 720 else 4, managed_group=True)
    log = run / 'server.log'
    launcher = ROOT / 'platform/minestom/build/install/craftov/bin/craftov'
    pack = {} if plain else dict(CRAFTOV_PACK_FILE=str(ROOT / 'build/minestom/pack/craftov.zip'),
                                 CRAFTOV_PACK_PORT=str(PACK))
    with log.open('wb') as out:
        server = subprocess.Popen([launcher], cwd=run, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT,
                                  env=dict(PATH=os.environ['PATH'], HOME=str(run), TMPDIR=str(run), LANG='en_US.UTF-8',
                                           JAVA_OPTS='-Djava.awt.headless=true', CRAFTOV_PORT=str(PORT), CRAFTOV_AUTH='local',
                                           CRAFTOV_CONTENT='content', CRAFTOV_WAIT_SECONDS='1', **pack))
    state = {}
    try:
        for _ in range(300):
            if server.poll() is not None:
                raise RuntimeError(f'Server exited, see {log}')
            if f'127.0.0.1:{PORT} maps=' in log.read_text(errors='replace'):
                break
            time.sleep(.1)
        if (shots.listener_pid(PORT) != server.pid or shots.process_cwd(server.pid) != run
                or not plain and shots.listener_pid(PACK) != server.pid):
            raise RuntimeError('Unexpected listener')
        mixed.launch_glfw(shots, cfg, state)
        session = shots.Session(cfg, None, state['agent'])
        client_log = shots.GAME_DIR / 'client-console.log'
        session.wait_until(lambda: '独立测试档案' in client_log.read_text(errors='replace'), 60, 'offline lobby')
        if not plain:
            session.wait_until(lambda: 'status=SUCCESSFULLY_LOADED' in log.read_text(), 60, 'pack accepted')
        time.sleep(11)  # Let the first-join chat warning clear the header.
        session.clear_chat()

        def capture(tag):
            time.sleep(.25)
            session.park_mouse()
            path = session.shot(tag)
            with Image.open(path) as image:
                assert image.size == (1280, height)
                return image.convert('RGB')

        def click(x, y):
            session.mouse_to(x * 4, y * 4)
            time.sleep(.22)
            session.xdo('click', '1')

        def expect(text):
            session.wait_until(lambda: text in client_log.read_text(errors='replace'), 25, text)

        def mask(frame, top, bottom, colors):
            band = frame.crop((160, top * 4, 1120, bottom * 4))
            return {i for i, rgb in enumerate(getattr(band, 'get_flattened_data', band.getdata)()) if rgb in colors}

        def title(frame):
            return mask(frame, 9, 25, {(255, 170, 0), (252, 168, 0)})

        def open_status(tag, *, card_y=None):
            if not plain and card_y is not None:
                # Click the first viewport before any scrolling, including after an Escape return.
                capture(tag + '-entry')
                click(66, card_y)
                return
            # Retain the original lower button path for both layouts.
            session.mouse_to(640, height // 2)
            session.xdo('click', '--repeat', '14', '5')
            capture(tag + '-entry')
            if plain:
                click(66, logical - 87)
            else:
                click(55, logical - 119)

        def buttons(frame, y, centers, width):
            edge = (0, 0, 0) if plain else (44, 51, 61)
            for x in centers:
                left, right = (x - width // 2) * 4, (x + width // 2) * 4
                for row in (y * 4, (y + 20) * 4 - 1):
                    if any(frame.getpixel((col, row)) != edge for col in range(left, right)):
                        raise RuntimeError(f'Clipped or misplaced button at {x}, {y}')

        def status(tag, number):
            frame = capture(tag)
            heading = title(frame)
            assert heading and heading != terminal
            buttons(frame, logical - 26, [160], 150)
            buttons(frame, top, [66, 160, 254], 92)
            buttons(frame, top + 22, [66, 160, 254] if number in (2, 3) else [113, 207], 92)
            # Distinguish pages by the white page-number line, not the changing clock or background.
            note = mask(frame, top - 24, top - 15, {(255, 255, 255), (252, 252, 252)})
            assert note and note == notes.setdefault(number, note)
            assert all(note != other for index, other in notes.items() if index != number)
            timer = mask(frame, top - 33, top - 24, {(85, 255, 255), (84, 252, 252)})
            assert timer, 'No active countdown'
            return timer

        logical = height // 4
        top = logical // 2 + 15  # Vanilla centers the 114 px block between the two fixed bars.
        notes = {}
        session.cmd('cv queue proving NORMAL')
        expect('行动 #1 · proving')
        time.sleep(3)
        session.clear_chat()
        active = json.loads(profile.read_text())
        departure = active['deployment']
        assert active['activeRaid'] == departure['raid'] and not active['reports']
        session.key('4')
        time.sleep(.5)
        with session.mouse():
            expect('已使用止痛药')
        session.cmd('cv')
        terminal = title(capture('terminal'))
        assert terminal
        open_status('first', card_y=68)  # Injury counts
        first = status('first', 1)
        time.sleep(2.1)
        assert status('first-live', 1) != first
        click(207, top + 32)
        status('second', 2)
        click(66, top + 32)
        status('previous', 1)
        click(160, logical - 16)
        assert title(capture('back')) == terminal
        open_status('escape')
        status('before-escape', 1)
        session.key('Escape')
        assert title(capture('escape')) == terminal
        # Re-enter from this terminal, without sending another command.
        open_status('reopened', card_y=50)  # Card heading
        status('reopened', 1)
        for number in range(2, 5):
            click(207 if number == 2 else 254, top + 32)
            last = status(f'page-{number}', number)
        time.sleep(2.1)
        assert status('last-live', 4) != last
        click(207, top + 32)
        status('refreshed', 4)
        click(254, top + 10)
        expect('已选中「肾上腺素」 · 快捷栏第 4 格')
        time.sleep(2.1)
        # Selection has closed the dialog. Parking the captured mouse would turn the camera.
        session.shot('selected')
        assert json.loads(profile.read_text())['deployment'] == departure
        # Each spawn on the built-in test map faces the common exit five blocks away.
        session.down('w')
        try:
            time.sleep(1.1)
        finally:
            session.up('w')
        session.shot('arrival')
        expect('撤离成功')
        expect('行动结算')
        capture('settled')
        final = json.loads(profile.read_text())
        expected = dict(loadout)
        expected[3] = expected.pop(23)
        assert final['loadout'] == {str(k): v for k, v in expected.items()}, final['loadout']
        assert not final.get('deployment') and not final.get('activeRaid')
        assert len(final['reports']) == 1 and final['stats']['extracts'] == 1
        trace = client_log.read_text(errors='replace')
        assert trace.count('已使用止痛药') == 1 and '已使用肾上腺素' not in trace
        assert trace.count('已选中「') == 1
        assert ('status=SUCCESSFULLY_LOADED' in log.read_text()) == (not plain)
        print(f'PASS 320x{logical}, rows {top * 4}..{(top + 20) * 4 - 1} and {(top + 22) * 4}..{(top + 42) * 4 - 1}, '
              'four pages, live timer, back, Esc, last stack selected intact, one extraction', flush=True)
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
    print('PASS short status', mode, shots.OUT)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    parser = argparse.ArgumentParser()
    parser.add_argument('--plain', action='store_true')
    parser.add_argument('--height', type=int, choices=(720, 960), default=720)
    parser.add_argument('--mc-dir', type=Path, default=mixed.GAME)
    args = parser.parse_args()
    main(args.plain, args.mc_dir, args.height)
