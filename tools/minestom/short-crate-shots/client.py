"""Verify all three pages of a 38-item crate on the actual vanilla or INF client."""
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

HERE = Path(__file__).resolve().parents[1]
ROOT = HERE.parents[1]
sys.path.insert(0, str(HERE / 'proxy'))
import mixed

PORT, PACK = 27132, 27133
mixed.CONTROL = 27134


def check_icons(frame):
    # Each reveal has its own silhouette and palette. A static missing texture must not pass.
    for index, (color, minimum) in enumerate((((255, 202, 99), 600), ((216, 229, 236), 300),
                                               ((58, 223, 199), 250), ((58, 223, 199), 200))):
        pixels = frame.crop((index*72, 0, index*72+64, 64)).getcolors(4096)
        matching = sum(n for n, rgb in pixels if max(abs(a-b) for a, b in zip(color, rgb)) <= 6)
        assert matching >= minimum, (index, matching)


def check_pages(folder):
    # Each item icon spans 16 logical pixels, separated by two-pixel gutters. Exclude the frame.
    pages = {}
    for tag in ('first', 'middle', 'last', 'returned'):
        with Image.open(folder / (tag + '.png')) as image:
            rgb = image.convert('RGB')
            occupied = []
            for index in range(27):
                x, y = 320 + index % 9 * 72, 96 + index // 9 * 72
                tile = rgb.crop((x, y, x+64, y+64))
                if len(tile.getcolors(4096)) > 1:
                    occupied.append(index)
            expected = list(range(2 if tag == 'last' else 18)) + [22]
            if tag != 'first':
                expected.append(18)
            if tag != 'last':
                expected.append(26)
            assert occupied == sorted(expected), (tag, occupied)
            pages[tag] = rgb.crop((320, 96, 961, 232)).tobytes()
    assert pages['middle'] == pages['returned'] and len(set(pages.values())) == 3


def check_catalog(session, log):
    import yaml
    items = yaml.safe_load((ROOT / 'src/main/resources/items.yml').read_bytes())['items']
    names = sorted(k for k, row in items.items() if row['category'] in ('VALUABLE', 'COLLECTIBLE'))
    assert len(names) == 43
    assets = ROOT / 'client/src/main/resources/assets/craftov_enhancement/textures/item/gui'
    session.cmd('fixturecatalog')
    session.wait_until(lambda: 'CATALOG 43 27' in log.read_text(), 10, 'catalog window')
    checks = []
    for page in range(3):
        if page:
            session.click_slot(26, 3)
        session.park_mouse()
        time.sleep(.8)
        with Image.open(session.shot(f'catalog-{page}')) as shot:
            assert shot.size == (1280, 720)
            frame = shot.convert('RGB')
        for index, name in enumerate(names[page*18:page*18+18]):
            # Four screen pixels per GUI pixel, two per source texel. Skip translucent plate fills.
            left, top = 316 + 72*(index % 9), 92 + 72*(index // 9)
            with Image.open(assets / (name + '.png')) as source:
                icon = source.convert('RGBA')
            colors = [(icon.getpixel((x, y)), frame.getpixel((left+2*x+1, top+2*y+1)))
                      for x in range(36) for y in range(36) if icon.getpixel((x, y))[3] == 255]
            matched = sum(max(abs(a-b) for a, b in zip(pixel, rgb)) <= 6 for pixel, rgb in colors)
            checks.append((name, matched, len(colors)))
    print('Catalog samples', checks, flush=True)
    assert all(total > 0 and hit >= .95 * total for _, hit, total in checks), checks
    print('PASS all 43 loot icons across three pages', flush=True)
    session.key('Escape')
    time.sleep(.5)


def check_reveal(session, run, log, height, scale, compact, inf):
    # The fixture only replaces slot 2 with a revealed stack and moves the clock to slot 3.
    rows = 3 if compact else 5
    left = (1280 // scale - 176) // 2 + 8
    top = (height // scale - (114 + 18 * rows)) // 2 + 18
    session.cmd('fixturereveal')
    session.wait_until(lambda: f'REVEAL READY {rows*9}' in log.read_text(), 10, 'reveal window')
    session.park_mouse()
    time.sleep(.85)

    def capture(name):
        with Image.open(session.shot('reveal-' + name)) as raw:
            assert raw.size == (1280, height)
            frame = raw.convert('RGB')
        # Sample the centers of all logical pixels, including the one-pixel gutter.
        return {(slot, x, y): frame.getpixel(((left + 18*slot + x)*scale + scale//2,
                                               (top + y)*scale + scale//2))
                for slot in range(9) for x in range(-1, 17) for y in range(-1, 17)}

    before = capture('before')
    (run / 'advance').touch(exist_ok=False)
    # The generic wait helper sleeps 500 ms between attempts, nearly the whole fade.
    deadline = time.monotonic() + 5
    while 'REVEAL SENT' not in log.read_text():
        if time.monotonic() >= deadline:
            raise RuntimeError('Server did not advance the search')
        time.sleep(.01)
    time.sleep(.10)
    current = capture('active')
    time.sleep(.8)
    after = capture('after')
    border = {k for k in before if k[1] in (-1, 16) or k[2] in (-1, 16)}
    # Both clients must visibly receive the item and the next clock. A frozen client
    # with no animated border must not pass the vanilla control.
    for frame in (current, after):
        delta = [k[0] for k in before.keys() - border if frame[k] != before[k]]
        assert set(delta) == {2, 3} and delta.count(2) >= 60 and delta.count(3) >= 20, set(delta)
    # The quality plate remains visible after the temporary corners disappear.
    if inf:
        red = {k for k in border if k[0] == 2 and after[k][0] > max(after[k][1:]) + 70}
        assert len(red) == 68, (len(red), after[2, -1, -1])
        assert all(before[k] == after[k] for k in border if k[0] != 2), 'Unexpected neighboring change'
        # The 235/255 common quality bar blends with either a light or themed dark well.
        for i in (0, 1):
            for x in range(-1, 17):
                color = after[i, x, 16]
                assert max(abs(c - target) for c, target in zip(color, (200, 204, 210))) <= 20, color
    changed = {k for k in border if current[k] != after[k]}
    corners = {(2, x, y) for _, x, y in border if (x < 3 or x >= 13) and (y < 3 or y >= 13)}
    assert len(corners) == 28
    assert changed == (corners if inf else set()), (len(changed), sorted(changed)[:8])
    for key in changed:
        r, g, b = current[key]
        assert min(g, b) > r + 45, (key, current[key])
    print('PASS reveal', rows, 'rows, scale', scale, 'changed border pixels', len(changed), flush=True)
    session.key('Escape')
    time.sleep(.5)


def main(plain, cache, inf, height, reveal_scale):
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
    run = Path(tempfile.mkdtemp(prefix=f'crate-{height}-{mode}-', dir=ROOT / 'build'))
    print(run, flush=True)
    shots.MC_DIR, shots.GAME_DIR = mixed.GAME, run / 'client'
    shots.AGENT_DIR, shots.OUT = run / 'agent', run / 'shots'
    name = 'Box' + secrets.token_hex(4)
    uid = shots.offline_uuid(name)
    profile = run / 'minestom-data' / 'players' / (uid + '.json')
    profile.parent.mkdir(parents=True)
    profile.write_text(json.dumps(dict(uuid=uid, name=name, receivedStarter=True, tutorialDone=True,
                                      briefed=True, level=8, money=75000, stash=[], mailbox=[],
                                      secure=[], loadout={})))
    shots.OPTIONS['forceUnicodeFont'] = 'true'
    wrapper = run / 'local-java'
    policy = f'(version 1)(allow default)(deny network-outbound (remote ip "*:*"))(allow network-outbound (remote ip "localhost:{PORT}") (remote ip "localhost:{PACK}"))'
    wrapper.write_text(f"#!/bin/sh\nexec /usr/bin/sandbox-exec -p '{policy}' /usr/bin/java \"$@\"\n")
    wrapper.chmod(0o700)
    cfg = SimpleNamespace(java=str(wrapper), name=name, size=f'1280x{height}', lang='zh_cn', port=PORT,
                          gui_scale=reveal_scale or 0, managed_group=True)
    log = run / 'server.log'
    libs = ROOT / 'platform/minestom/build/install/craftov/lib'
    subprocess.run(['javac', '-J-Djava.awt.headless=true', '-proc:none', '-cp', str(libs / '*'), '-d', run,
                    Path(__file__).with_name('CrateShots.java')], check=True)
    launch = ['java', '-Djava.awt.headless=true', '-cp', f'{run}:{libs}/*',
              'net.infnetwork.snowball.craftov.minestom.loot.CrateShots']
    pack = {} if plain else dict(CRAFTOV_PACK_FILE=str(ROOT / 'build/minestom/pack/craftov.zip'),
                                 CRAFTOV_PACK_PORT=str(PACK))
    with log.open('wb') as out:
        server = subprocess.Popen(launch, cwd=run, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT,
                                  env=dict(PATH=os.environ['PATH'], HOME=str(run), TMPDIR=str(run), LANG='en_US.UTF-8',
                                           CRAFTOV_PORT=str(PORT), CRAFTOV_AUTH='local',
                                           CRAFTOV_CONTENT=str(ROOT / 'build/world-content'), CRAFTOV_WAIT_SECONDS='1', **pack))
    state = {}
    try:
        for _ in range(300):
            if server.poll() is not None:
                raise RuntimeError(f'Server exited, see {log}')
            if 'CRATE READY' in log.read_text(errors='replace'):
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

        # Auto plus Unicode picks scale four even at 720 px; the usual scale calculator picks three.
        cfg.gui_scale = reveal_scale or 4
        compact = height // cfg.gui_scale < 222
        if inf:
            from inf_fixture import verify_trace
            verify_trace(client_log.read_text(errors='replace'), 'LOBBY')
        elif compact:
            session.cmd('cv menu compact')
            time.sleep(.8)
            session.key('Escape')
            time.sleep(.5)
        if reveal_scale:
            check_reveal(session, run, log, height, reveal_scale, compact, inf)
        if compact:
            session.cmd('fixturescan')
            session.wait_until(lambda: 'SCAN 27' in log.read_text(), 10, 'paused search opened')
            time.sleep(.8)
            session.park_mouse()
            frames = []
            for n in range(3):
                time.sleep(.22)
                with Image.open(session.shot(f'scan-{n}')) as shot:
                    frames.append(shot.convert('RGB').crop((320, 96, 960, 160)))
            if inf:
                assert 'Enabled local Craftov search models v2 (v1 fallback)' in client_log.read_text(errors='replace')
                # Only the active cell may animate. The first three are revealed and the fifth is hidden.
                for index in range(5):
                    samples = {frame.crop((index*72, 0, index*72+64, 64)).tobytes() for frame in frames}
                    assert (len(samples) > 1) == (index == 3), (index, len(samples))
                for frame in frames:
                    check_icons(frame)
            session.key('Escape')
            time.sleep(.5)
        if inf and compact and height == 720 and cfg.gui_scale == 4:
            check_catalog(session, log)
        session.cmd('fixturecrate')
        session.wait_until(lambda: 'OPEN ' in log.read_text(), 10, 'crate opened')
        time.sleep(.8)
        size = int(re.search(r'^OPEN (\d+)$', log.read_text(), re.M)[1])
        if size != (27 if compact else 45):
            session.park_mouse()
            session.shot('wrong-size')
            raise AssertionError(f'Unexpected slot count {size}')

        def capture(tag):
            session.park_mouse()
            time.sleep(.25)
            with Image.open(session.shot(tag)) as image:
                assert image.size == (1280, height)
                rgb = image.convert('RGB')
                # The pack replaces the five-row chest frame. The shulker frame stays vanilla.
                rows = 3 if compact else 5
                scale = cfg.gui_scale
                top = (height // scale - 114 - rows * 18) // 2 * scale
                # The shulker frame ends one GUI pixel earlier than the five-row chest.
                bottom = top + (165 if compact else 202) * scale
                color = (0, 0, 0) if compact or plain else (7, 9, 12)
                for y in (top, bottom):
                    # In the themed chest the first bottom pixel is blended with the hotbar label.
                    assert all(rgb.getpixel((640, y+i)) == color for i in range(1, scale)), (tag, y)
                print(tag, 'frame', top, bottom+3, flush=True)

        capture('first')
        if compact:
            session.click_slot(26, 3)
            capture('middle')
            session.click_slot(26, 3)
            capture('last')
            session.click_slot(18, 3)
            capture('returned')
            check_pages(shots.OUT)
            session.click_slot(0, 3)
            session.click_slot(22, 3)
            expected = ['18 CARRY', '0 ALL']
        else:
            session.click_slot(37, 5)
            session.click_slot(44, 5)
            expected = ['37 CARRY', '0 ALL']
        time.sleep(.6)
        assert re.findall(r'^SELECT (.*)$', log.read_text(), re.M) == expected
        if plain:
            assert 'status=SUCCESSFULLY_LOADED' not in log.read_text()
        session.key('Escape')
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
    print('PASS crate layout', mode, shots.OUT)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    parser = argparse.ArgumentParser()
    parser.add_argument('--plain', action='store_true')
    parser.add_argument('--inf', action='store_true', help='Let INF provide the screen height')
    parser.add_argument('--mc-dir', type=Path, default=mixed.GAME)
    parser.add_argument('--height', type=int, choices=(720, 960), default=720)
    parser.add_argument('--reveal-scale', type=int, choices=(2, 4), help='Also check the temporary reveal border')
    args = parser.parse_args()
    main(args.plain, args.mc_dir, args.inf, args.height, args.reveal_scale)
