"""Capture ranked eligibility before signup in two local vanilla deployment layouts."""
import hashlib
import json
import os
import secrets
import signal
import sys
import tempfile
import time
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

from PIL import Image

import dialog_matrix as driver
import mixed

PORT, ORIGIN, CONTROL = 27242, 27243, 27244
CASES = {'packed': (1280, 720, 4), 'plain': (1280, 720, 4), 'normal': (1600, 900, 3)}


def exercise(shots, run, case, state, *, arrival, fabric):
    width, height, scale = CASES[case]
    packed, compact = case != 'plain', case != 'normal'
    shots.OPTIONS['forceUnicodeFont'] = str(compact).lower()
    name = 'Rank' + secrets.token_hex(4)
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

    session.wait_until(lambda: '独立测试档案' in connected(), 65, 'first join')
    if packed:
        session.wait_until(lambda: 'status=SUCCESSFULLY_LOADED' in (run / 'server.log').read_text(), 60, 'pack')
    time.sleep(12)
    session.key('Escape')
    time.sleep(.5)
    session.clear_chat()
    before = json.loads(profile.read_text())
    rows, rank, quote = (3, 14, 20) if compact else (5, 32, 42)
    session.cmd('cv deploy ' + ('compact' if compact else 'chest'))
    time.sleep(.7)

    def hover(slot, tag):
        session.mouse_to(*session.slot_center(slot, rows))
        time.sleep(.5)
        with Image.open(session.shot(tag)) as frame:
            assert frame.size == (width, height)

    hover(rank, 'rank')
    session.xdo('click', '1')
    time.sleep(.7)
    hover(quote, 'quote')
    start = len(connected())
    session.xdo('click', '1')
    session.wait_until(lambda: '本人未就绪 · 排位赛需要账号等级 3' in connected()[start:], 8, 'rank rejection')
    after = json.loads(profile.read_text())
    assert before['money'] == after['money'] and not after.get('activeRaid') and not after.get('deployment')


def main():
    if sys.platform != 'darwin' or os.getenv('SHOTS_JOIN') or not (mixed.ROOT / '.git').is_file():
        raise SystemExit('Use an independent macOS worktree without a server override')
    jar = mixed.GAME / 'versions' / driver.VERSION / f'{driver.VERSION}.jar'
    if hashlib.sha1(jar.read_bytes()).hexdigest() != mixed.VERSIONS[driver.VERSION]:
        raise RuntimeError('Unexpected cached client')
    folder = Path(tempfile.mkdtemp(dir=mixed.ROOT / 'build', prefix='rank-gate-'))
    print(folder, flush=True)
    with patch.multiple(driver, PORT=PORT, ORIGIN=ORIGIN, CONTROL=CONTROL, CASES=CASES,
                        exercise=exercise), patch.object(mixed, 'CONTROL', CONTROL):
        for case in CASES:
            shots = mixed.load_shots()
            shots.VERSION, shots.MC_DIR = driver.VERSION, mixed.GAME
            driver.run_case(shots, folder, case)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    main()
