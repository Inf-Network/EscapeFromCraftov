"""Click the vanilla deployment dialog in separate, locally owned macOS clients."""
import argparse
import hashlib
import json
import os
import re
import secrets
import signal
import subprocess
import tempfile
import time
from pathlib import Path
from types import SimpleNamespace

from PIL import Image

from mixed import CONTROL, GAME, ROOT, VERSIONS, client_wrapper, launch_glfw, load_shots, stop_child

VERSION = '1.21.11'
PORT, ORIGIN = 26436, 26437
BUILD = ROOT / 'build'
PACK = BUILD / 'minestom/pack/craftov.zip'
LAUNCHER = ROOT / 'platform/minestom/build/install/craftov/bin/craftov'
CASES = {
    'narrow': (1280, 960, 4), 'fractional': (1600, 900, 3), 'large': (3456, 1956, 8),
    'plain': (1600, 900, 3), 'auto': (1280, 960, 0), 'scale2': (1600, 900, 2),
    'hd3': (1920, 1080, 3), 'hd4': (1920, 1080, 4),
    'scale6': (3456, 1956, 6), 'scale7': (3456, 1956, 7),
}


def selected_row(path, scale, chosen):
    # Vanilla caps the vertical padding of tall dialogs. Locate the actual gold
    # border to avoid clicking the difficulty row at e.g. 1920x1080, scale 3.
    with Image.open(path) as shot:
        image = shot.convert('RGB')
    pixels = image.load()
    center = image.width // 2
    columns = [center + (chosen + dx) * scale for dx in range(-22, 23, 2)]
    for y in range(32 * scale, 100 * scale):
        if sum(pixels[x, y] == (242, 181, 68) for x in columns) >= 21:
            return y
    raise RuntimeError(f'Selected map border missing from {path}')


def verify_maps(text):
    # A missing export would silently use a flat test platform also named proving.
    loaded = re.search(rf'127\.0\.0\.1:{PORT} maps=\[([^\]]+)\]', text)
    if not loaded or not {'chiyuan', 'proving', 'rustport'}.issubset(loaded.group(1).split(', ')):
        raise RuntimeError('Expected the three exported raid maps')


def verify_server(shots, process, folder, packed):
    # Do not connect to a listener owned by another checkout, even after a failed startup.
    ports = (PORT, ORIGIN) if packed else (PORT,)
    if process.poll() is not None or shots.process_cwd(process.pid) != folder:
        raise RuntimeError(f'Lost test server in {folder}')
    for port in ports:
        if shots.listener_pid(port) != process.pid:
            raise RuntimeError(f'Unexpected listener at {port}')


def exercise(shots, run, case, state, *, arrival=False, fabric=False):
    width, height, scale = CASES[case]
    packed = case != 'plain'
    name = 'Gui' + secrets.token_hex(5)
    cfg = SimpleNamespace(port=PORT, java=str(run / 'local-java'), size=f'{width}x{height}',
                          lang='zh_cn', gui_scale=scale, name=name, managed_group=True)
    shots.GAME_DIR, shots.AGENT_DIR, shots.OUT = run / 'client', run / 'agent', run / 'shots'
    client_wrapper(run, allow_pack=packed, proxy_port=PORT, pack_port=ORIGIN)
    launch_glfw(shots, cfg, state, fabric=fabric)
    session = shots.Session(cfg, None, state['agent'])
    log = shots.GAME_DIR / 'client-console.log'
    if session.link.call('ping').split()[1] != cfg.size:
        raise RuntimeError(f'The display cannot render {cfg.size}')

    def connected():
        data = log.read_text(errors='replace')
        if state['child'].poll() is not None or any(error in data for error in (
                'Disconnected from server', 'Client disconnected with reason:', 'Failed to load server resource pack')):
            raise RuntimeError(f'Client disconnected or resource reload failed, see {log}')
        return data

    def loaded():
        data = connected()
        if not packed:
            return '[CHAT]' in data and 'server/00000000/' not in data
        reload = data.rsplit('Reloading ResourceManager:', 1)[-1]
        return 'server/00000000/' in reload and 'blocks.png-atlas' in reload

    def capture(view):
        session.park_mouse()
        time.sleep(.5)
        if not loaded():
            raise RuntimeError('Resource pack status changed')
        return session.shot(view)

    unit = session.gui_scale()

    def tap(x, y):
        session.mouse_to(width // 2 + x * unit, y)
        time.sleep(.25)
        session.xdo('click', '1')
        time.sleep(.6)

    session.wait_until(loaded, 65, 'lobby and requested resource state')
    if packed:
        downloads = shots.GAME_DIR / 'downloads'
        record = json.loads((downloads / 'log.json').read_text().splitlines()[-1])
        expected = hashlib.sha1(PACK.read_bytes()).hexdigest()
        if (record['url'] != f'http://127.0.0.1:{ORIGIN}/craftov-{expected}.zip'
                or record['hash'] != expected or hashlib.sha1((downloads / record['file']['name']).read_bytes()).hexdigest() != expected):
            raise RuntimeError('Wrong resource pack')
    time.sleep(4)
    session.key('Escape')
    time.sleep(.5)
    session.clear_chat()
    session.cmd('cv')
    capture('terminal')
    session.key('Escape')
    time.sleep(.5)
    session.cmd('cv deploy')
    before = capture('before')
    if packed:
        top = selected_row(before, unit, -35)
        tap(124, top + 21 * unit)
        selected = capture('selected')
        if abs(selected_row(selected, unit, 101) - top) > unit:
            raise RuntimeError('Selected the wrong row')
        start = (85, top + 120 * unit)
    else:
        # The fallback has its own three-column layout at 1600x900, scale 3.
        tap(94, height // 2 + 4 * unit)
        capture('selected')
        start = (47, height // 2 + 92 * unit)
    offset = len(connected())
    tap(*start)
    session.wait_until(lambda: '已加入匹配 proving' in connected()[offset:], 8, 'clicked Proving Ground')
    if arrival:
        profile = run / 'server/minestom-data/players' / f'{shots.offline_uuid(name)}.json'
        session.wait_until(lambda: profile.exists() and json.loads(profile.read_text()).get('activeRaid'),
                           10, 'saved deployment')
        epoch = time.monotonic()
        for delay, tag in [(1.25, 'flyover'), (3.25, 'descent'), (5.8, 'approach')]:
            time.sleep(max(0, epoch + delay - time.monotonic()))
            session.shot(tag)
        if '行动 #' in connected()[offset:]:
            raise RuntimeError('Unexpected early arrival')
    session.wait_until(lambda: re.search(r'行动 #\d+ · proving · 小队 \d+', connected()[offset:]), 25, 'correct raid')
    time.sleep(.7)
    session.shot('landing')
    time.sleep(2.3)
    session.clear_chat()
    capture('raid')
    session.cmd('cv leave confirm')
    session.wait_until(lambda: '行动结算' in connected()[offset:], 10, 'settlement')
    file = run / 'server/minestom-data/players' / f'{shots.offline_uuid(name)}.json'
    profile = json.loads(file.read_text())
    reports = profile['reports']
    if (profile.get('activeRaid') or profile.get('deployment') or len(reports) != 1
            or reports[0]['map'] != '试验场' or '放弃' not in reports[0]['outcome']):
        raise RuntimeError('Expected exactly one settled raid')


def run_case(shots, directory, case, *, arrival=False, fabric=False, connections=1):
    packed = case != 'plain'
    for port in (PORT, ORIGIN, CONTROL):
        if shots.listener_pid(port) is not None:
            raise RuntimeError(f'Port {port} is already in use')
    run = directory / case
    folder = run / 'server'
    folder.mkdir(parents=True)
    env = dict(PATH=os.environ['PATH'], HOME=str(folder), LANG='en_US.UTF-8', TMPDIR=str(folder),
               JAVA_OPTS='-Djava.awt.headless=true', CRAFTOV_AUTH='local', CRAFTOV_PORT=str(PORT),
               CRAFTOV_CONTENT=str(BUILD / 'world-content'), CRAFTOV_WAIT_SECONDS='2')
    if arrival:
        env['CRAFTOV_ENTRY_CAMERA'] = 'true'
    if packed:
        env.update(CRAFTOV_PACK_FILE=str(PACK), CRAFTOV_PACK_PORT=str(ORIGIN))
    log = run / 'server.log'
    state = {}
    with log.open('xb') as output:
        server = subprocess.Popen([LAUNCHER], cwd=folder, stdin=subprocess.PIPE, stdout=output,
                                  stderr=subprocess.STDOUT, env=env)
    try:
        deadline = time.monotonic() + 45
        while f'127.0.0.1:{PORT} maps=' not in log.read_text(errors='replace'):
            if server.poll() is not None or time.monotonic() > deadline:
                raise RuntimeError(f'Server startup failed, see {log}')
            time.sleep(.2)
        verify_maps(log.read_text(errors='replace'))
        verify_server(shots, server, folder, packed)
        exercise(shots, run, case, state, arrival=arrival, fabric=fabric)
        verify_server(shots, server, folder, packed)
    finally:
        blocked = signal.pthread_sigmask(signal.SIG_BLOCK, {signal.SIGINT, signal.SIGTERM})
        try:
            try:
                stop_child(state.get('child'))
            finally:
                if server.poll() is None:
                    server.communicate(b'stop\n', timeout=25)
        finally:
            try:
                stop_child(server)
            finally:
                signal.pthread_sigmask(signal.SIG_SETMASK, blocked)
    loaded = log.read_text(errors='replace').count('status=SUCCESSFULLY_LOADED')
    if loaded != (connections if packed else 0):
        raise RuntimeError(f'Unexpected pack acknowledgement count {loaded}')
    if server.returncode:
        raise RuntimeError(f'Server did not stop cleanly, see {log}')
    print('PASS', case, CASES[case], run / 'shots', flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cases', nargs='*', help='Default all. Available ' + ', '.join(CASES))
    parser.add_argument('--arrival', action='store_true', help='Capture the optional terrain-only entry flight')
    parser.add_argument('--inf', action='store_true', help='Use the local INF Fabric build and the cached API')
    args = parser.parse_args()
    cases = args.cases or list(CASES)
    if set(cases) - set(CASES) or len(set(cases)) != len(cases):
        parser.error('Invalid or repeated case')
    shots = load_shots()
    if not shots.MACOS or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise SystemExit('Use a linked worktree on macOS with no SHOTS_JOIN override')
    for area in ('craftov_lobby', 'craftov_tpl_proving'):
        region = BUILD / 'world-content/templates' / area / 'region'
        if not any(file.stat().st_size > 0 for file in region.glob('r.*.*.mca')):
            raise RuntimeError(f'Missing region data in {region}')
    jar = GAME / 'versions' / VERSION / (VERSION + '.jar')
    if hashlib.sha1(jar.read_bytes()).hexdigest() != VERSIONS[VERSION]:
        raise RuntimeError('Expected the cached vanilla 1.21.11 client')
    shots.VERSION, shots.MC_DIR = VERSION, GAME
    directory = Path(tempfile.mkdtemp(dir=BUILD, prefix='dialog-matrix-'))
    print('Run directory', directory, flush=True)
    for case in cases:
        if args.inf:
            shots = load_shots()
            shots.VERSION, shots.MC_DIR = VERSION, GAME
        run_case(shots, directory, case, arrival=args.arrival, fabric=args.inf)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    main()
