"""Check the initial briefing in a fresh, local 1.21.11 profile without scrolling."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import secrets
import signal
import sys
import tempfile
import time
from types import SimpleNamespace
from unittest.mock import patch

from PIL import Image

import dialog_matrix as driver
import mixed

ROOT = mixed.ROOT
PORT, ORIGIN, CONTROL = 27242, 27243, 27244
CASES = {'plain': (1280, 720, 4), 'packed': (1280, 720, 4), 'inf': (1280, 720, 4),
         'normal': (1600, 900, 3)}


def exercise(shots, run, case, state, *, arrival, fabric, control):
    width, height, scale = CASES[case]
    packed = case != 'plain'
    shots.OPTIONS['forceUnicodeFont'] = str(case != 'normal').lower()
    name = 'Guide' + secrets.token_hex(4)
    cfg = SimpleNamespace(port=PORT, java=str(run / 'local-java'), size=f'{width}x{height}',
                          lang='zh_cn', gui_scale=scale, name=name, managed_group=True)
    shots.GAME_DIR, shots.AGENT_DIR, shots.OUT = run / 'client', run / 'agent', run / 'shots'
    mixed.client_wrapper(run, allow_pack=packed, proxy_port=PORT, pack_port=ORIGIN)
    mixed.launch_glfw(shots, cfg, state, fabric=fabric)
    session = shots.Session(cfg, None, state['agent'])
    log = shots.GAME_DIR / 'client-console.log'
    profile = run / 'server/minestom-data/players' / f'{shots.offline_uuid(name)}.json'

    def connected():
        text = log.read_text(errors='replace')
        if state['child'].poll() is not None or 'Client disconnected with reason:' in text:
            raise RuntimeError('Lost local client')
        return text

    def capture(tag):
        session.park_mouse()
        time.sleep(.5)
        with Image.open(session.shot(tag)) as image:
            assert image.size == (width, height)
            return image.convert('RGB')

    session.wait_until(lambda: '独立测试档案' in connected(), 65, 'first join')
    if packed:
        session.wait_until(lambda: 'status=SUCCESSFULLY_LOADED' in (run / 'server.log').read_text(), 60, 'pack')
    time.sleep(12)
    if fabric:
        from inf_fixture import verify_trace
        verify_trace(connected(), 'LOBBY')
    first = capture('first')
    if control:
        print('Captured initial control', case, flush=True)
        return

    def controls(frame, count):
        # Locate every white button label on the same row. The fixed footer is separate.
        # GUI rounding and wrapping make a constant physical y unsuitable across windows.
        centers = [-94, 0, 94] if count == 3 else [-102, -34, 34, 102]
        x = [width//2 + dx * scale for dx in centers]
        rows = []
        # Vanilla caps the top padding even when the dialog has spare vertical space.
        for y in range(116*scale, min(height - 30*scale, 165*scale), scale):
            areas = [frame.crop((center - 21*scale, y, center + 21*scale, y + scale)) for center in x]
            if all(sum(area.convert('L').histogram()[252:]) >= scale for area in areas):
                rows.append(y)
        if len(rows) < 4:
            raise RuntimeError(f'Not all {count} labels visible on one row, {rows}')
        y = (rows[-1] + rows[0] + scale) // 2
        assert y + 10*scale <= height - 30*scale
        return [(center, y) for center in x]

    def click(locations, index):
        session.mouse_to(*locations[index])
        time.sleep(.2)
        session.xdo('click', '1')
        time.sleep(.65)

    def choose(locations, index, muted):
        start = len(connected())
        click(locations, index)
        message = '已跳过指引' if muted else '已开启新手指引'
        session.wait_until(lambda: message in connected()[start:], 8, message)
        data = json.loads(profile.read_text())
        assert data['briefed'] and bool(data.get('guideMuted')) == muted

    first_row = controls(first, 3)
    click(first_row, 0)
    second = capture('second')
    middle_row = controls(second, 4)
    click(middle_row, 1)
    third = capture('third')
    last_row = controls(third, 3)
    # Prove the pages really turned. Compare the title glyphs, not the world behind them.
    def title(frame):
        strip = frame.crop((width//2 - 90*scale, 8*scale, width//2 + 90*scale, 26*scale))
        mask = {n for n, color in enumerate(getattr(strip, 'get_flattened_data', strip.getdata)())
                if color in ((255, 170, 0), (252, 168, 0))}
        assert mask
        return frozenset(mask)
    pages = [title(frame) for frame in (first, second, third)]
    assert len(set(pages)) == 3
    click(last_row, 0)
    assert title(capture('previous')) == pages[1]
    click(middle_row, 0)
    assert title(capture('return')) == pages[0]
    muted = case in ('plain', 'normal')
    choose(first_row, 2 if muted else 1, muted)
    for number in (2, 3):
        session.cmd('cv guide ' + str(number))
        time.sleep(.55)
        direct = capture('direct-' + str(number))
        assert title(direct) == pages[number - 1]
        locations = controls(direct, 4 if number == 2 else 3)
        muted = not muted
        choose(locations, -1 if muted else -2, muted)
    print('PASS three pages, forward and back, direct links and persisted choice', case, muted, flush=True)
    mixed.stop_child(state['child'])
    time.sleep(1)
    # Fabric edits the screenshot hook source for its class loader. Give the second
    # process a fresh module so these edits are applied exactly once per launch.
    shots = mixed.load_shots()
    shots.VERSION, shots.MC_DIR = driver.VERSION, mixed.GAME
    shots.OPTIONS['forceUnicodeFont'] = str(case != 'normal').lower()
    shots.GAME_DIR, shots.AGENT_DIR, shots.OUT = run / 'rejoin', run / 'rejoin-agent', run / 'shots'
    mixed.launch_glfw(shots, cfg, state, fabric=fabric)
    session = shots.Session(cfg, None, state['agent'])
    log = shots.GAME_DIR / 'client-console.log'
    session.wait_until(lambda: '独立测试档案' in connected(), 65, 'second join')
    if packed:
        session.wait_until(lambda: (run / 'server.log').read_text().count('status=SUCCESSFULLY_LOADED') == 2, 60, 'second pack')
    time.sleep(4)
    if fabric:
        verify_trace(connected(), 'LOBBY')
    capture('rejoin')
    start = len(connected())
    # A second briefing would swallow the chat key. Do not send Escape here.
    session.cmd('cv status')
    session.wait_until(lambda: '大厅' in connected()[start:], 8, 'no repeated briefing')
    data = json.loads(profile.read_text())
    assert data['briefed'] and bool(data.get('guideMuted')) == muted
    print('PASS same account returned directly to lobby', case, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cases', nargs='+', choices=CASES)
    parser.add_argument('--control', action='store_true')
    args = parser.parse_args()
    if sys.platform != 'darwin' or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise SystemExit('Use an independent macOS worktree without a server override')
    jar = mixed.GAME / 'versions' / driver.VERSION / f'{driver.VERSION}.jar'
    if hashlib.sha1(jar.read_bytes()).hexdigest() != mixed.VERSIONS[driver.VERSION]:
        raise RuntimeError('Unexpected cached client')
    folder = Path(tempfile.mkdtemp(dir=ROOT / 'build', prefix='briefing-'))
    print(folder, flush=True)
    launcher = ROOT / 'build/control/bin/craftov' if args.control else driver.LAUNCHER
    def check(*values, **options):
        exercise(*values, **options, control=args.control)
    with patch.multiple(driver, PORT=PORT, ORIGIN=ORIGIN, CONTROL=CONTROL, CASES=CASES,
                        LAUNCHER=launcher, exercise=check), patch.object(mixed, 'CONTROL', CONTROL):
        for case in args.cases:
            shots = mixed.load_shots()
            shots.VERSION, shots.MC_DIR = driver.VERSION, mixed.GAME
            driver.run_case(shots, folder, case, fabric=case == 'inf', connections=1 if args.control else 2)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    main()
