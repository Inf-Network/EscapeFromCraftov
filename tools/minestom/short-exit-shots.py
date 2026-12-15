"""Exercise raid exit dialogs on a disposable 1.21.11 vanilla client."""
import argparse
import hashlib
import importlib.util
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
from PIL import Image

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(HERE / 'proxy'))
import mixed

spec = importlib.util.spec_from_file_location('results', HERE / 'settlement-shots.py')
results = importlib.util.module_from_spec(spec)
spec.loader.exec_module(results)
PORT, PACK = 27151, 27152
mixed.CONTROL = 27153


def clock_line(frame, top):
    # Foreground is 252 in vanilla and 255 with the pack. The switch detail clock sits
    # farther to the right than the one in the list. Compare the first text row only.
    mask = frame.crop((200, 132, 1080, top * 4)).convert('L').point(lambda p: 255 if p >= 250 else 0)
    bounds = mask.getbbox()
    assert bounds is not None, 'missing body text'
    return mask.crop((0, bounds[1], mask.width, bounds[1] + 36)).tobytes()


def full_rows(frame, plain, centers):
    # Both horizontal borders must be visible inside the scroll pane. Exclude the fixed footer.
    border = (0, 0, 0) if plain else (44, 51, 61)
    return [y for y in range(33, frame.height // 4 - 33 - 20 + 1)
            if all(frame.getpixel(((x + delta) * 4, (y + edge) * 4)) == border
                   for x in centers for delta in (-40, 0, 40) for edge in (0, 19))]


def controls(frame, plain, detail):
    groups = [[160]] if detail else [[66, 160, 254], [113, 207]]
    rows = [full_rows(frame, plain, centers) for centers in groups]
    assert all(len(row) == 1 for row in rows), f'Missing or clipped control row {rows}'
    if not detail:
        assert rows[1][0] == rows[0][0] + 22, rows
    return [row[0] for row in rows]


def main(plain, cache, tall):
    if not __debug__:
        raise RuntimeError('The screenshot checks require Python assertions')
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
    mode = ('tall-' if tall else 'short-') + ('plain' if plain else 'packed')
    run = Path(tempfile.mkdtemp(prefix=f'exit-{mode}-', dir=ROOT / 'build'))
    print(run, flush=True)
    shots.MC_DIR, shots.GAME_DIR = mixed.GAME, run / 'client'
    shots.AGENT_DIR, shots.OUT = run / 'agent', run / 'shots'
    name = 'Exit' + secrets.token_hex(4)
    uid = shots.offline_uuid(name)
    profile = run / 'minestom-data' / 'players' / (uid + '.json')
    profile.parent.mkdir(parents=True)
    profile.write_text(json.dumps(dict(uuid=uid, name=name, receivedStarter=True, tutorialDone=True,
                                      briefed=True, level=8, money=75000, stash=[], mailbox=[], secure=[])))
    shots.OPTIONS['forceUnicodeFont'] = 'false' if tall else 'true'
    wrapper = run / 'local-java'
    policy = f'(version 1)(allow default)(deny network-outbound (remote ip "*:*"))(allow network-outbound (remote ip "localhost:{PORT}") (remote ip "localhost:{PACK}"))'
    wrapper.write_text(f"#!/bin/sh\nexec /usr/bin/sandbox-exec -p '{policy}' /usr/bin/java \"$@\"\n")
    wrapper.chmod(0o700)
    height = 960 if tall else 720
    cfg = SimpleNamespace(java=str(wrapper), name=name, size=f'1280x{height}', lang='zh_cn', port=PORT,
                          gui_scale=4 if tall else 0, managed_group=True)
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
        if not plain and shots.listener_pid(PACK) != server.pid:
            raise RuntimeError('Unexpected pack listener')
        mixed.launch_glfw(shots, cfg, state)
        session = shots.Session(cfg, None, state['agent'])
        client_log = shots.GAME_DIR / 'client-console.log'
        session.wait_until(lambda: '独立测试档案' in client_log.read_text(errors='replace'), 60, 'offline lobby')
        if not plain:
            session.wait_until(lambda: 'status=SUCCESSFULLY_LOADED' in log.read_text(), 60, 'pack accepted')
        time.sleep(9)  # Let the first-join chat warning clear the header.
        session.clear_chat()

        def capture(label):
            session.park_mouse()
            time.sleep(.5)
            path = session.shot(label)
            with Image.open(path) as image:
                frame = image.convert('RGB')
            assert frame.size == (1280, height)
            assert results.measured_scale(frame, plain) == 4, 'unexpected GUI scale'
            return frame

        def click(x, y):
            session.mouse_to(x * 4, y * 4)
            time.sleep(.13)
            session.xdo('click', '1')
            time.sleep(.45)

        def scroll():
            session.mouse_to(600, 320)
            for _ in range(12):
                session.xdo('click', '5')
                time.sleep(.045)
            time.sleep(.4)

        def title(frame):
            # Only the foreground title glyphs. The world and HUD behind the dialog keep animating.
            header = frame.crop((260, 44, 996, 96))
            mask = bytes((r >= 250 and 165 <= g <= 172 and b == 0) for r, g, b in zip(*(band.tobytes() for band in header.split())))
            assert any(mask), 'missing title'
            return mask

        def stable(label, detail):
            first = capture(label)
            rows = controls(first, plain, detail)
            scroll()
            # Even after an attempted scroll, the whole grid must fit and the clock must tick.
            time.sleep(1.2)
            again = capture(label + '-tick')
            assert title(first) == title(again), 'timer changed the page'
            assert rows == controls(again, plain, detail), 'timer moved the controls'
            assert clock_line(first, rows[0]) != clock_line(again, rows[0]), 'clock did not change'
            print(label, 'rows at', rows, flush=True)
            return title(again), rows

        session.cmd('cv queue proving NORMAL')
        session.wait_until(lambda: '行动 #' in client_log.read_text(errors='replace'), 25, 'raid')
        time.sleep(2)
        session.clear_chat()
        before = json.loads(profile.read_text())
        assert before['activeRaid'] == before['deployment']['raid']
        session.cmd('cv')
        time.sleep(.7)
        if plain:
            # Only the original terminal scrolls. The exits action is in the last three-column row.
            scroll()
        home = capture('terminal')
        if plain:
            buttons = full_rows(home, plain, [66, 160, 254])
            assert len(buttons) == 2, f'missing exit action {buttons}'
            click(66, buttons[-1] + 10)
        else:
            click(158, 106)
        first, rows = stable('first', False)
        click(113, rows[1] + 10)
        second, rows = stable('second', False)
        assert first != second
        click(66, rows[0] + 10)
        detail, rows = stable('detail-4', True)
        assert detail not in (first, second)
        click(160, rows[0] + 10)
        assert title(capture('refreshed-4')) == detail
        click(160, height // 4 - 16)
        back = capture('back-2')
        assert title(back) == second
        click(113, controls(back, plain, False)[1] + 10)
        previous = capture('back-1')
        assert title(previous) == first
        click(207, controls(previous, plain, False)[1] + 10)
        assert title(capture('refreshed-1')) == first
        session.key('Escape')
        time.sleep(.5)
        assert title(capture('return')) == title(home)
        assert json.loads(profile.read_text()) == before
        assert ('status=SUCCESSFULLY_LOADED' in log.read_text()) != plain
        print('PASS next, exit 4, refresh, return, previous, refresh, Escape, profile unchanged')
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
    print('Captured', mode, shots.OUT)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    parser = argparse.ArgumentParser()
    parser.add_argument('--plain', action='store_true')
    parser.add_argument('--tall', action='store_true')
    parser.add_argument('--mc-dir', type=Path, default=mixed.GAME)
    args = parser.parse_args()
    main(args.plain, args.mc_dir, args.tall)
