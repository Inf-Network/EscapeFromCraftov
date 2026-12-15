"""Exercise temporary chat, HUD recovery and the settings editor on a local Fabric client."""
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

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools/minestom/proxy'))
import dialog_matrix as driver
import mixed
from inf_fixture import verify_trace

PORT, PACK, CONTROL = 26666, 26667, 26668
CASES = {'standard': (1600, 900, 3), 'scale2': (1600, 900, 2), 'hd4': (1920, 1080, 4),
         'narrow': (1280, 960, 4), 'unicode': (1280, 720, 0)}


def stamina(path, scale):
    # Read the last gold meter row in the left column, away from the text and the hotbar.
    with Image.open(path) as image:
        frame = image.convert('RGB')
    return next((y for y in range(frame.height - 1, 25 * scale, -1)
                 if all(frame.getpixel((x * scale, y)) == (255, 199, 88) for x in (49, 55, 61))), None)


def exercise(shots, run, case, state, *, arrival, fabric):
    width, height, scale = CASES[case]
    unit = scale or 4
    shots.OPTIONS['forceUnicodeFont'] = str(case == 'unicode').lower()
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

    def capture(label):
        time.sleep(.7)
        if not loaded():
            raise RuntimeError('Lost resource pack')
        verify_trace(text(), 'RAID')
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
    session.cmd('cv help')
    capture('many')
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
    cases = parser.parse_args().cases or list(CASES)
    if set(cases) - CASES.keys() or len(set(cases)) != len(cases):
        parser.error('Choose distinct supported GUI cases')
    if sys.platform != 'darwin' or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise SystemExit('Run in a linked macOS worktree without SHOTS_JOIN')
    jar = mixed.GAME / 'versions' / driver.VERSION / f'{driver.VERSION}.jar'
    if hashlib.sha1(jar.read_bytes()).hexdigest() != mixed.VERSIONS[driver.VERSION]:
        raise RuntimeError('Unexpected cached vanilla client')
    folder = Path(tempfile.mkdtemp(dir=ROOT / 'build', prefix='hud-chat-'))
    print(folder, flush=True)
    # Reuse the owned server lifecycle without starting a proxy or using its ports.
    with patch.multiple(driver, PORT=PORT, ORIGIN=PACK, CONTROL=CONTROL, CASES=CASES, exercise=exercise), \
            patch.object(mixed, 'CONTROL', CONTROL):
        for case in cases:
            shots = mixed.load_shots()
            shots.VERSION, shots.MC_DIR = driver.VERSION, mixed.GAME
            driver.run_case(shots, folder, case, fabric=True)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    main()
