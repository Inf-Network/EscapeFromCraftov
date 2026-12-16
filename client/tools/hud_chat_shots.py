"""Exercise temporary chat, HUD recovery and the settings editor on a local Fabric client."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import secrets
import shutil
import signal
import sys
import tempfile
import time
import zipfile
from types import SimpleNamespace
from unittest.mock import patch

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools/minestom/proxy'))
import dialog_matrix as driver
import mixed
from inf_fixture import verify_trace

PORT, PACK, CONTROL = 26666, 26667, 26668
CASES = {'standard': (1600, 900, 3), 'scale2': (1600, 900, 2), 'hd4': (1920, 1080, 4),
         'narrow': (1280, 960, 4), 'unicode': (1280, 720, 0),
         'portrait224': (448, 608, 2), 'portrait240': (480, 600, 2),
         'wide225': (1920, 900, 4), 'wide240': (1920, 960, 4)}
SUMMARY = {'unicode', 'portrait224', 'portrait240', 'wide225'}


def help_received(log):
    # The vanilla logger escapes newlines inside a single server message.
    for line in log.splitlines():
        if '[System] [CHAT] 地图 ' in line:
            rows = line.split(r'\n')
            if len(rows) >= 10 and rows[1].startswith('/cv guide ') and '/cv report ' in rows[-1]:
                return True
    return False


def summary_glyphs(letters='生命体力'):
    # Use the client's own 16x16 glyphs, independent of the world behind the HUD.
    version = mixed.GAME / 'versions' / driver.VERSION / (driver.VERSION + '.json')
    index = json.loads(version.read_text())['assetIndex']['id']
    assets = mixed.GAME / 'assets'
    objects = json.loads((assets / 'indexes' / (index + '.json')).read_text())['objects']
    digest = objects['minecraft/font/unifont.zip']['hash']
    wanted = {f'{ord(c):04X}'.encode(): c for c in letters}
    masks = {}
    with zipfile.ZipFile(assets / 'objects' / digest[:2] / digest) as archive:
        name, = (n for n in archive.namelist() if n.endswith('.hex'))
        with archive.open(name) as source:
            for row in source:
                if row[:4] in wanted and row[4:5] == b':':
                    masks[wanted[row[:4]]] = int(row[5:], 16)
    if len(masks) != len(wanted):
        raise RuntimeError('Missing vanilla summary glyphs')
    return masks


def check_help(frame, unit, summary):
    # With default chat settings the ten visible lines end 40 GUI pixels above the bottom.
    chat = frame.convert('L')
    for i in range(10):
        end = frame.height - (40 + 9 * i) * unit
        band = chat.crop((2 * unit, end - 9 * unit, min(frame.width, 320 * unit), end))
        if band.histogram()[255] < 12 * unit * unit:
            raise RuntimeError(f'Missing visible help line {i + 1} from the bottom')
    if not summary:
        return
    masks = summary_glyphs()
    pixels = frame.load()

    def glyph(x):
        bits = 0
        for dy in range(16):
            for dx in range(16):
                color = pixels[x * unit + dx * unit // 2, 11 * unit + dy * unit // 2]
                bits = (bits << 1) | (color == (244, 247, 246))
        return bits

    # Health starts at x=14, stamina follows the variable-width health value.
    if glyph(14) != masks['生'] or glyph(23) != masks['命']:
        raise RuntimeError('Missing 生命 in the top summary')
    if not any(glyph(x) == masks['体'] and glyph(x + 9) == masks['力'] for x in range(40, 60)):
        raise RuntimeError('Missing 体力 in the top summary')


def check_reason(frame, unit, phrase):
    # The second summary line starts at y=22. Look for the actual unifont glyphs,
    # independent of timer width, surrounding labels and the scene behind the HUD.
    masks = summary_glyphs(phrase)
    pixels = frame.load()
    def symbol(x):
        bits = 0
        for y in range(16):
            for dx in range(16):
                rgb = pixels[x*unit + dx*unit//2, 22*unit + y*unit//2]
                bits = (bits << 1) | (rgb == (255, 199, 88))
        return bits
    if not any(all(symbol(x + i*9) == masks[char] for i, char in enumerate(phrase))
               for x in range(14, frame.width // unit - len(phrase)*9)):
        raise RuntimeError('Missing gold summary text ' + phrase)
    print('PASS summary shows', phrase, flush=True)


def nearby_exits(folder):
    # A private copy keeps the real terrain. Start inside an unaffordable paid exit.
    # A short walk north changes the HUD to a real extraction countdown.
    src = driver.BUILD / 'world-content'
    original = (src / 'maps/proving.yml').read_bytes()
    if hashlib.sha256(original).hexdigest() != '9bb735367c0079e7077aa2fbe3b5a36d1521096e0396ed3b63c56a9b7d3dd023':
        raise RuntimeError('Unexpected proving map')
    if any(p.is_symlink() for p in src.rglob('*')):
        raise RuntimeError('Use a local map export')
    target = folder / 'world-content'
    shutil.copytree(src, target)
    data = original.decode('utf-8')
    head = data[:data.index('spawns:')]
    tail = data[data.index('containers:'):]
    points = """spawns:
- {x: 13.5, y: 65.0, z: 95.5, yaw: 180.0, group: 1}
extracts:
- {id: hold, name: 常驻撤离点, x: 13.5, y: 65.0, z: 89.5, radius: 2.5, type: ALWAYS, seconds: 12}
- {id: cost, name: 付费撤离点, x: 13.5, y: 65.0, z: 95.5, radius: 2.5, type: PAID, seconds: 6, cost: 9999999}
"""
    (target / 'maps/proving.yml').write_text(head + points + tail, encoding='utf-8')


def stamina(path, scale):
    # Read the last gold meter row in the left column, away from the text and the hotbar.
    with Image.open(path) as image:
        frame = image.convert('RGB')
    # Body and armor shift the v3 bar right; portrait clients also scale it down.
    probes = ((62, 68, 74), (52, 57, 62), (48, 52, 56))
    return next((y for y in range(frame.height - 1, 25 * scale, -1)
                 if any(all(frame.getpixel((x * scale, y)) == (255, 199, 88) for x in row)
                        for row in probes)), None)


def exercise(shots, run, case, state, *, arrival, fabric, check_exits=False):
    width, height, scale = CASES[case]
    unit = scale or 4
    shots.OPTIONS['forceUnicodeFont'] = str(case in SUMMARY).lower()
    shots.GAME_DIR, shots.AGENT_DIR, shots.OUT = run / 'client', run / 'agent', run / 'shots'
    wrapper = run / 'local-java'
    policy = f'''(version 1)(allow default)(deny network-outbound (remote ip "*:*"))
(allow network-outbound (remote ip "localhost:{PORT}") (remote ip "localhost:{PACK}"))
(deny network-inbound (local ip "*:*"))(allow network-inbound (local ip "localhost:*"))'''
    wrapper.write_text(f'''#!/bin/sh
exec /usr/bin/sandbox-exec -p '{policy}' /usr/bin/java "$@"
''')
    wrapper.chmod(0o700)
    cfg = SimpleNamespace(port=PORT, java=str(wrapper), size=f'{width}x{height}', lang='zh_cn',
                          gui_scale=scale, name='Hud' + secrets.token_hex(4), managed_group=True)
    mixed.launch_glfw(shots, cfg, state, fabric=True)
    session = shots.Session(cfg, None, state['agent'])
    if session.link.call('ping').split()[1] != cfg.size:
        raise RuntimeError('Unexpected framebuffer size')

    def text():
        log = (shots.GAME_DIR / 'client-console.log').read_text(errors='replace')
        if state['child'].poll() is not None or 'Client disconnected with reason:' in log:
            raise RuntimeError('Lost Fabric client')
        return log

    def loaded():
        reload = text().rsplit('Reloading ResourceManager:', 1)[-1]
        return 'server/00000000/' in reload and 'blocks.png-atlas' in reload

    def capture(label, phase='RAID'):
        time.sleep(.7)
        if not loaded():
            raise RuntimeError('Lost resource pack')
        verify_trace(text(), phase)
        return session.shot(label)

    session.wait_until(loaded, 70, 'pack')
    time.sleep(3)
    session.key('Escape')
    time.sleep(.6)
    session.clear_chat()
    session.cmd('cv queue proving NORMAL')
    session.wait_until(lambda: ' -> RAID' in text() and '行动 #' in text(), 25, 'Proving raid')
    time.sleep(2)
    capture('arrival')
    session.clear_chat()
    idle = stamina(capture('clear'), unit)
    start = len(text())
    session.cmd('cv status')
    session.wait_until(lambda: '行动 #' in text()[start:], 8, 'one new line')
    single = stamina(capture('single'), unit)
    session.key('t')
    if stamina(capture('open'), unit) is not None:
        raise RuntimeError('HUD still present in focused chat')
    session.key('Escape')
    if single is None or single != stamina(capture('closed'), unit) or single >= height - 49 * unit:
        raise RuntimeError('Chat overlaps the stamina meter or closing chat changed its anchor')
    if case == 'standard' and not single < idle:
        raise RuntimeError('Expected the skill and vitals stack to move for one line')
    start = len(text())
    session.cmd('cv help')
    session.wait_until(lambda: help_received(text()[start:]), 8, 'new multi-line /cv help response')
    with Image.open(capture('many')) as image:
        check_help(image.convert('RGB'), unit, case in SUMMARY)
        if check_exits:
            check_reason(image.convert('RGB'), unit, '余额不足')
    if check_exits:
        session.down('w')
        try:
            session.wait_until(lambda: ' -> EXTRACTING' in text()[start:], 4, 'entered nearby exit')
        finally:
            session.up('w')
        with Image.open(capture('countdown', 'EXTRACTING')) as image:
            check_help(image.convert('RGB'), unit, True)
            check_reason(image.convert('RGB'), unit, '撤离中')
        session.wait_until(lambda: '撤离成功' in text()[start:] and '行动结算' in text()[start:], 25, 'extraction')
        return
    print('PASS ten visible help rows' + (' and 生命 / 体力 summary' if case in SUMMARY else ''), flush=True)
    session.key('k')
    capture('editor')
    session.key('Escape')
    capture('back')
    time.sleep(8.5)
    if idle is None or stamina(capture('expired'), unit) != idle:
        raise RuntimeError('Temporary chat did not release the original HUD position')
    print('Stamina bottom pixel, clear / one message / recovered', idle, single, idle, flush=True)
    if case in ('standard', 'unicode'):
        # Use the large side column and the short two-row layout respectively.
        controls = ([(445, 65), (445, 132), (445, 200), (485, 273)] if case == 'standard'
                    else [(60, 116), (160, 116), (260, 116), (260, 153)])
        session.key('k')
        time.sleep(.6)
        for x, y in controls:
            session.mouse_to(x * unit, y * unit)
            time.sleep(.2)
            session.xdo('click', '1')
            time.sleep(.25)
        settings = shots.GAME_DIR / 'config/inf-hud.json'
        expected = dict(density='compact', opacity=100, coordinates=False)
        if json.loads(settings.read_text()) != expected:
            raise RuntimeError('Editor save did not apply the three requested settings')
        session.cmd('cv status')
        capture('compact')
        session.key('k')
        time.sleep(.5)
        x, y = controls[0]
        session.mouse_to(x * unit, y * unit)
        session.xdo('click', '1')
        capture('draft')
        session.key('Escape')
        capture('cancelled')
        if json.loads(settings.read_text()) != expected:
            raise RuntimeError('Cancelled draft changed the saved settings')
    session.cmd('cv leave confirm')
    session.wait_until(lambda: '行动结算' in text(), 15, 'settlement')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cases', nargs='*', help=', '.join(CASES))
    parser.add_argument('--exit-check', action='store_true', help='Use a private map copy for blocked exit and countdown checks')
    args = parser.parse_args()
    cases = args.cases or (['unicode'] if args.exit_check else list(CASES))
    if args.exit_check and set(cases) - SUMMARY:
        parser.error('Exit check needs a short summary case')
    if set(cases) - CASES.keys() or len(set(cases)) != len(cases):
        parser.error('Choose distinct supported GUI cases')
    if sys.platform != 'darwin' or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise SystemExit('Run in a linked macOS worktree without SHOTS_JOIN')
    jar = mixed.GAME / 'versions' / driver.VERSION / f'{driver.VERSION}.jar'
    if hashlib.sha1(jar.read_bytes()).hexdigest() != mixed.VERSIONS[driver.VERSION]:
        raise RuntimeError('Unexpected cached vanilla client')
    folder = Path(tempfile.mkdtemp(dir=ROOT / 'build', prefix='hud-chat-'))
    print(folder, flush=True)
    if args.exit_check:
        nearby_exits(folder)
    def run_hud(*values, **options):
        exercise(*values, **options, check_exits=args.exit_check)
    # Reuse the owned server lifecycle without starting a proxy or using its ports.
    with patch.multiple(driver, PORT=PORT, ORIGIN=PACK, CONTROL=CONTROL, CASES=CASES, exercise=run_hud,
                        BUILD=folder if args.exit_check else driver.BUILD), \
            patch.object(mixed, 'CONTROL', CONTROL):
        for case in cases:
            shots = mixed.load_shots()
            shots.VERSION, shots.MC_DIR = driver.VERSION, mixed.GAME
            driver.run_case(shots, folder, case, fabric=True)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    main()
