"""Check the 320 by 180 short trader and system mail on the unmodified 1.21.11 client."""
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
from PIL import Image, ImageChops

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(HERE / 'proxy'))
import mixed

PORT, PACK = 27011, 27012
mixed.CONTROL = 27013


def default_view(frame, tag):
    # The unmodified shulker texture begins at (72, 6) in the 320 x 180 viewport.
    # Check for actual title glyphs with clear margins, not just the outer frame.
    band = frame.crop((78 * 4, 9 * 4, 242 * 4, 23 * 4))
    background = Image.new('RGB', band.size, band.getpixel((0, 0)))
    bounds = ImageChops.difference(band, background).getbbox()
    assert bounds is not None, f'{tag}: empty title'
    left, top, right, bottom = bounds
    assert 0 < left < right < band.width and 0 < top < bottom < band.height, (tag, bounds)
    # The pack tints occupied slots. Check bevel contrast and the visible panel below
    # each slot, allowing the highlights to be grey as well as white.
    pixels = frame.convert('L').load()
    for i in range(9):
        x = (80 + 18 * i) * 4
        top, bottom, panel = (pixels[x + 32, y * 4] for y in (147, 164, 165))
        left, right = (pixels[x + dx * 4, 156 * 4] for dx in (-1, 16))
        assert top < 80 and top + 100 < panel < bottom, (tag, 'hotbar row', i, top, bottom, panel)
        assert left < 80 and left + 20 < right, (tag, 'hotbar column', i, left, right)


def main(plain):
    if not __debug__:
        raise RuntimeError('This regression requires Python assertions')
    shots = mixed.load_shots()
    if not shots.MACOS or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise RuntimeError('Use the independent macOS worktree with no server override')
    for port in (PORT, PACK, mixed.CONTROL):
        if shots.listener_pid(port) is not None:
            raise RuntimeError(f'Port {port} is busy')
    version = '1.21.11'
    shots.VERSION = version
    jar = mixed.GAME / 'versions' / version / f'{version}.jar'
    if hashlib.sha1(jar.read_bytes()).hexdigest() != mixed.VERSIONS[version]:
        raise RuntimeError('Expected vanilla 1.21.11')
    run = Path(tempfile.mkdtemp(prefix='trade-plain-' if plain else 'trade-packed-', dir=ROOT / 'build'))
    print(run, flush=True)
    shots.MC_DIR, shots.GAME_DIR = mixed.GAME, run / 'client'
    shots.AGENT_DIR, shots.OUT = run / 'agent', run / 'shots'
    name = 'Shop' + secrets.token_hex(4)
    uid = shots.offline_uuid(name)
    profile = run / 'minestom-data' / 'players' / (uid + '.json')
    profile.parent.mkdir(parents=True)
    now = int(time.time() * 1000)
    letters = [dict(id=f'id{i}', title=f'机库补给 {i:02}', body='请查收本次行动补给。', time=now+i,
                    claimed=False, money=i*100, items=[]) for i in range(1, 26)]
    attachment = dict(id='tape', amount=2)
    letters[12]['items'] = [attachment]
    profile.write_text(json.dumps(dict(uuid=uid, name=name, receivedStarter=True, tutorialDone=True,
                                       briefed=True, money=75000, loadout={}, stash=[], mail=letters)))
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
        if shots.listener_pid(PACK) != (None if plain else server.pid):
            raise RuntimeError('Unexpected pack listener')
        mixed.launch_glfw(shots, cfg, state)
        session = shots.Session(cfg, None, state['agent'])
        client_log = shots.GAME_DIR / 'client-console.log'
        session.wait_until(lambda: '独立测试档案' in client_log.read_text(errors='replace'), 60, 'offline lobby')
        if not plain:
            session.wait_until(lambda: 'status=SUCCESSFULLY_LOADED' in log.read_text(), 60, 'pack accepted')
        time.sleep(11)  # Let the first-join chat warning clear the header.
        assert shots.pack_state(client_log.read_text(errors='replace'))[0] == (None if plain else 'applied')
        session.clear_chat()

        def aim(slot, rows=3):
            top = (6 if rows == 3 else -21) + (height - 720) // 8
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
                frame = image.convert('RGB')
            if rows == 6:
                # A tall chest extends beyond both screen edges, with or without the dark skin.
                border = (0, 0, 0) if plain else (7, 9, 12)
                assert all(frame.getpixel((x, y)) == border for x in (288, 990) for y in (12, 700)), tag
            elif hover is None:
                # The entire 166 GUI pixel shulker frame must fit at scale four.
                edges = [y for y in range(height) if frame.getpixel((640, y)) == (0, 0, 0)]
                assert edges[:4] == [24, 25, 26, 27] and edges[-4:] == [684, 685, 686, 687], tag
            return frame

        def title(frame):
            # Compare parked frames only. A hovered tooltip can cover part of the title.
            area = frame.crop((320, 44, 960, 88))
            assert len(area.getcolors()) > 1
            return area.tobytes()

        def occupied(frame, slot):
            x, y = 320 + slot % 9 * 72, 96 + slot // 9 * 72
            return len(frame.crop((x, y, x + 64, y + 64)).getcolors(4096)) > 1

        def reopen(command):
            session.key('Escape')
            time.sleep(.4)
            session.cmd('cv ' + command)
            time.sleep(.8)

        def saved():
            return json.loads(profile.read_text())

        # Neither command may inherit a manual row preference from the other test.
        session.cmd('cv trader')
        time.sleep(.8)
        default_shop = capture('trade-default')
        default_view(default_shop, 'trader')
        reopen('mail')
        default_mail = capture('mail-default')
        default_view(default_mail, 'mail')
        assert title(default_mail) != title(default_shop)
        assert saved()['money'] == 75000 and not any(letter['claimed'] for letter in saved()['mail'])

        reopen('trader')
        assert title(capture('trade-reopened')) == title(default_shop)
        click(8)
        capture('trade-switch', 26, 6)
        click(26, 6)
        shop = capture('trade-home')
        assert title(shop) == title(default_shop)
        click(8)
        capture('trade-standard', 26, 6)
        reopen('menu compact')
        click(9)
        assert title(capture('terminal-trade')) == title(shop)
        click(23)
        capture('trade')
        capture('trade-quote', 0)
        click(0)
        session.wait_until(lambda: saved()['money'] == 74080, 6, 'one purchase')
        assert sum(v['amount'] for v in saved()['loadout'].values() if v['id'] == 'bandage') == 1
        click(19)
        first = capture('trade-first')
        click(17)
        second = capture('trade-next')
        assert title(first) != title(second)
        # Check both the current 12 + 2 catalogue split and the direction of the visible arrow.
        cells = [*range(6), *range(9, 15), 15, 17]
        assert [i for i in cells if occupied(first, i)] == cells[:-2] + [17]
        assert [i for i in cells if occupied(second, i)] == [0, 1, 15]
        click(26)
        capture('service')
        capture('service-mail', 3)
        click(3)
        inbox = capture('mail')
        assert title(inbox) == title(default_mail)
        click(8)
        capture('mail-standard', 26, 6)
        reopen('menu compact')
        click(14)
        assert title(capture('terminal-mail')) == title(inbox)
        click(26)
        next_mail = capture('mail-page-two')
        assert title(inbox) != title(next_mail)
        assert not occupied(inbox, 18) and occupied(next_mail, 18) and occupied(next_mail, 26)
        capture('mail-next', 0)
        click(8)
        capture('mail-switch', 26, 6)
        click(26, 6)
        assert title(capture('mail-restored')) == title(next_mail)
        capture('mail-return', 0)
        assert saved()['money'] == 74080 and not saved()['stash']
        click(0)
        session.wait_until(lambda: saved()['money'] == 75380, 6, 'one attachment')
        assert [letter['id'] for letter in saved()['mail'] if letter['claimed']] == ['id13']
        assert saved()['stash'] == [attachment]
        capture('mail-read', 0)
        click(19)
        stash = capture('shared-stash')
        assert occupied(stash, 0) and not occupied(stash, 1)
        reopen('stash')
        assert title(stash) == title(capture('stash-command'))
        assert saved()['money'] == 75380 and saved()['stash'] == [attachment]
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
    assert log.read_text().count('status=SUCCESSFULLY_LOADED') == int(not plain)
    for port in (PORT, PACK, mixed.CONTROL):
        assert shots.listener_pid(port) is None
    print('PASS vanilla short trader and mail', 'plain' if plain else 'packed', shots.OUT)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    parser = argparse.ArgumentParser()
    parser.add_argument('--plain', action='store_true')
    main(parser.parse_args().plain)
