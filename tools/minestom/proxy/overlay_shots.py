"""Capture the server HUD on a private vanilla client with the proxy sidebar policy."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import secrets
import shlex
import shutil
import signal
import subprocess
import sys
import tempfile
import time
from types import SimpleNamespace
from unittest.mock import patch

import dialog_matrix as driver
import mixed
from practice_trace import enable_trace, trace

PORT, ORIGIN, CONTROL = 27242, 27243, 27244
CASES = {'normal': (1600, 900, 3), 'short': (1280, 720, 4), 'plain': (1280, 720, 4),
         'wide': (1920, 1080, 2), 'inf': (1600, 900, 3), 'inf-short': (1280, 720, 4)}


def score_map(folder):
    # A single post on the flat east strip. The client still needs to join, play and settle normally.
    import yaml
    content = folder / 'content'
    shutil.copytree(driver.BUILD / 'world-content', content)
    path = content / 'maps/proving.yml'
    data = yaml.safe_load(path.read_text())
    data.update(spawns=[dict(group=1, x=109.5, y=65, z=56.5, yaw=180)],
                ai=[dict(x=109.5, y=65, z=54, count=1, radius=3, kind='patrol')],
                bosses=[], containers=[], switches=[],
                extracts=[dict(id='exit', name='常驻撤离点', type='ALWAYS', x=109.5, y=65, z=30.5, radius=2, seconds=3)])
    path.write_text(yaml.safe_dump(data, allow_unicode=True))
    return content


def has_score_row(image, size):
    # The 3x GUI and the scaled 4x Unicode HUD both render a 6 by 39 accent.
    # Count the glyphs separately so an empty panel or duplicate row cannot pass.
    from PIL import Image
    with Image.open(image) as frame:
        if frame.size != size:
            raise RuntimeError(f'Unexpected framebuffer {frame.size}')
        width, height = size
        def gold(left, right):
            crop = frame.crop((width - left, 100, width - right, min(height // 2, 265))).convert('RGB')
            return sum(pixel == (242, 201, 76) for pixel in crop.getdata())
        bar, text = gold(36, 16), gold(180, 36)
        if bar < 5 and text < 5:
            return False
        if not (210 <= bar <= 260 and 440 <= text <= 600):
            raise RuntimeError(f'Unexpected score row in {image.name}: bar={bar}, text={text}')
        return True


def score_case(session, connected, profile, run, size):
    from inf_fixture import verify_trace
    verify_trace(connected(), 'RAID')
    start = len(connected())
    if has_score_row(run / 'shots/raid.png', size):
        raise RuntimeError('Score before event')
    for index in range(7):
        session.xdo('click', '1')
        time.sleep(.23)
        frame = session.shot(f'score-{index}', quick=True)
        first = time.monotonic()
        session.develop()
        if has_score_row(frame, size):
            break
    else:
        raise RuntimeError('No score appeared')
    # Measure from the first rendered receipt. Sample while it is active, then
    # check clearance on either side of the five-second lifetime, including a late echo.
    for delay in (1, 2, 3, 4, 5.5, 6):
        time.sleep(max(0, first + delay - time.monotonic()))
        frame = session.shot(f'after-{delay}', quick=True)
        elapsed = time.monotonic() - first
        session.develop()
        visible = has_score_row(frame, size)
        print(f'Score at {elapsed:.3f}s: {visible}', flush=True)
        if abs(elapsed - delay) > .2 or visible != (delay < 5):
            raise RuntimeError('Unexpected score timing')
    verify_trace(connected(), 'RAID')
    session.cmd('cv leave confirm')
    session.wait_until(lambda: '行动结算' in connected()[start:], 12, 'settlement')
    session.wait_until(lambda: json.loads(profile.read_text()).get('reports'), 5, 'saved report')
    time.sleep(.6)  # Include the delayed local chat fallback after the lobby transition.
    text = connected()
    verify_trace(text, 'LOBBY')
    if any('[CHAT]' in line and '已击败' in line for line in text[start:].splitlines()):
        raise RuntimeError('Unexpected score chat')
    data = json.loads(profile.read_text())
    if data.get('activeRaid') or data.get('deployment') or len(data['reports']) != 1:
        raise RuntimeError('Expected one settled raid')
    report = data['reports'][0]
    if (report['map'] != '试验场' or report['tier'] != '机密' or '放弃' not in report['outcome']
            or report['aiKills'] != 1 or report['kills'] != 0):
        raise RuntimeError('Wrong score or raid in settlement report')
    print('PASS one settled score without duplicate chat', run, flush=True)


def exercise(shots, run, case, state, *, arrival, fabric):
    width, height, scale = CASES[case]
    packed = case != 'plain'
    shots.OPTIONS['forceUnicodeFont'] = str(case in ('plain', 'short', 'inf-short')).lower()
    name = 'View' + secrets.token_hex(4)
    if shots.SCORE_TEST:
        # Match guards-test.js. This tier guarantees exactly one resident per configured post.
        subprocess.run(['node', '-e', 'require("./eligible")(...process.argv.slice(1))', run / 'server', name],
                       cwd=Path(__file__).resolve().parents[1], check=True)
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
    time.sleep(8)
    session.key('Escape')
    time.sleep(.6)
    session.clear_chat()
    if shots.MARKER_TEST:
        session.cmd('cv range')
        session.wait_until(lambda: '已进入个人靶场' in connected(), 20, 'practice')
        time.sleep(2)
        session.clear_chat()
        session.shot('range-before')
        receipt = len(trace(run))
        start = len(connected())
        session.xdo('click', '1')
        for index in range(12):
            session.shot('marker-' + str(index), quick=True)
            time.sleep(.035)
        session.develop()
        session.wait_until(lambda: 'FINE 命中复位靶' in trace(run)[receipt:]
                           or shots.BASELINE and '命中复位靶' in connected()[start:], 6, 'confirmed practice hit')
        if not shots.BASELINE and '命中复位靶' in connected()[start:]:
            raise RuntimeError('Unexpected practice chat notification')
        time.sleep(.5)
        session.shot('expired')
        session.cmd('cv leave')
        session.wait_until(lambda: '原配装已恢复' in connected()[start:], 8, 'exit practice')
        time.sleep(.7)
        session.shot('range-return')
        return
    if shots.CONDITION_TEST:
        session.key('k', gap=.65)
        session.shot('example')
        session.key('Escape', gap=.5)
    session.cmd('cv queue proving CONFIDENTIAL' if shots.SCORE_TEST else 'cv queue proving NORMAL')
    session.wait_until(lambda: '行动 #' in connected(), 20, 'raid')
    time.sleep(3.5)
    session.clear_chat()
    session.key('1')
    time.sleep(1.4)
    session.shot('raid')
    if shots.SCORE_TEST:
        score_case(session, connected, profile, run, (width, height))
        return
    if shots.CONDITION_TEST:
        session.key('k', gap=.65)
        session.shot('live-settings')
        session.key('Escape', gap=.55)
        session.cmd('cv help')
        time.sleep(.7)
        session.shot('with-chat')
        session.clear_chat()
        time.sleep(.8)
        session.shot('cleared')
    elif shots.RETICLE_TEST:
        for key, label in [('Shift_L', 'sneak'), ('a', 'moving')]:
            session.xdo('keydown', key)
            try:
                time.sleep(.5)
                session.shot(label)
            finally:
                session.xdo('keyup', key)
            time.sleep(.5)
        session.shot('stopped')
        with session.mouse(1):
            for i in range(5):
                time.sleep(.15)
                session.shot('pulse-' + str(i), quick=True)
        session.develop()
        time.sleep(.9)
        session.shot('rested')
        with session.mouse(3):
            time.sleep(.85)
            session.shot('focused')
        time.sleep(.8)
        session.shot('released')
    elif shots.PROGRESS_TEST:
        session.xdo('click', '1')
        time.sleep(.6)
        session.shot('spent')
        session.key('q', gap=.14)
        session.shot('start')
        time.sleep(.55)
        session.shot('partial')
        session.key('2', gap=.07)
        session.shot('switch', quick=True)
        session.develop()
        time.sleep(.9)
        session.shot('other')
        session.key('5', gap=.5)
        session.shot('empty-hand')
        session.key('1', gap=.04)
        for index in range(10):
            time.sleep(.045)
            session.shot('drawing-' + str(index), quick=True)
        session.develop()
        time.sleep(1.1)
        session.shot('cancelled')
        session.key('q', gap=.25)
        for index in range(8):
            session.shot('progress-' + str(index), quick=True)
            time.sleep(.32)
        session.develop()
        time.sleep(.8)
        session.shot('complete')
    elif shots.HOLD_TEST:
        with session.mouse(3):
            time.sleep(.85)
            session.shot('focused')
        time.sleep(.8)
        session.shot('released')
        with session.mouse(1):
            for i in range(7):
                time.sleep(.18)
                session.shot('held-' + str(i), quick=True)
        session.develop()
        time.sleep(.6)
        session.shot('after')
        time.sleep(.55)
        session.shot('idle')
        for _ in range(3):
            session.xdo('click', '1')
            time.sleep(.35)
        session.shot('clicks')
        session.key('2')
        time.sleep(1.3)
        session.shot('second')
        with session.mouse(1):
            time.sleep(1.1)
        time.sleep(.6)
        session.shot('second-held')
        session.key('1')
        time.sleep(1.3)
        with session.mouse(1):
            time.sleep(.45)
            session.key('e')
            time.sleep(.8)
            session.shot('inventory')
        session.key('Escape')
        time.sleep(.65)
        session.shot('closed')
        time.sleep(.7)
        session.shot('still')
    else:
        session.xdo('click', '1')
        for i in range(5):
            session.shot('action-' + str(i), quick=True)
            time.sleep(.05)
        session.develop()
        time.sleep(.45)
        session.shot('after')
        session.key('2')
        time.sleep(1.3)
        session.shot('second')
    session.key('5')
    time.sleep(.5)
    session.shot('supplies')
    session.cmd('cv leave confirm')
    session.wait_until(lambda: '行动结算' in connected(), 12, 'settlement')
    time.sleep(1)
    session.key('Escape')
    time.sleep(.8)
    session.clear_chat()
    session.shot('return')
    data = json.loads(profile.read_text())
    assert not data.get('activeRaid') and not data.get('deployment')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cases', nargs='+', choices=CASES)
    parser.add_argument('--condition', action='store_true', help='Check gear, condition preview and chat avoidance')
    parser.add_argument('--baseline', action='store_true')
    parser.add_argument('--reticle', action='store_true', help='Check the center glyph across movement, input and slot changes')
    parser.add_argument('--progress', action='store_true', help='Check hand animation progress and interruption')
    parser.add_argument('--marker', action='store_true', help='Capture a confirmed practice event frame-by-frame')
    parser.add_argument('--hold', action='store_true', help='Check held input and release across menus and slot changes')
    parser.add_argument('--score', action='store_true', help='Check one real guard score on the INF HUD')
    args = parser.parse_args()
    if args.score and (set(args.cases) - {'inf', 'inf-short'} or args.baseline or args.reticle or args.condition
                       or args.progress or args.marker or args.hold):
        parser.error('--score requires only INF cases and no other scenarios')
    if args.condition and (any(case not in ('inf', 'inf-short') for case in args.cases)
                           or args.reticle or args.progress or args.marker or args.hold):
        parser.error('--condition requires only INF cases and no other scenarios')
    if sys.platform != 'darwin' or os.getenv('SHOTS_JOIN') or not (mixed.ROOT / '.git').is_file():
        raise SystemExit('Use an independent macOS worktree without a server override')
    jar = mixed.GAME / 'versions' / driver.VERSION / f'{driver.VERSION}.jar'
    if hashlib.sha1(jar.read_bytes()).hexdigest() != mixed.VERSIONS[driver.VERSION]:
        raise RuntimeError('Unexpected cached client')
    folder = Path(tempfile.mkdtemp(dir=mixed.ROOT / 'build', prefix='overlay-'))
    print(folder, flush=True)
    launcher = mixed.ROOT / 'build/baseline/bin/craftov' if args.baseline else driver.LAUNCHER
    wrapper = folder / 'local-server'
    config = enable_trace(folder) if args.marker else None
    wrapper.write_text('#!/bin/sh\nexport CRAFTOV_STATUS_PANEL=false\n'
                       + ('export CRAFTOV_CONTENT=' + shlex.quote(str(score_map(folder))) + '\n' if args.score else '')
                       + ('export JAVA_OPTS="$JAVA_OPTS -Djava.util.logging.config.file="'
                          + shlex.quote(str(config)) + '\n' if config else '')
                       + 'exec ' + shlex.quote(str(launcher)) + '\n')
    wrapper.chmod(0o700)
    with patch.multiple(driver, PORT=PORT, ORIGIN=ORIGIN, CONTROL=CONTROL, CASES=CASES,
                        LAUNCHER=wrapper, exercise=exercise), patch.object(mixed, 'CONTROL', CONTROL):
        for case in args.cases:
            shots = mixed.load_shots()
            shots.CONDITION_TEST = args.condition
            shots.RETICLE_TEST = args.reticle
            shots.PROGRESS_TEST = args.progress
            shots.BASELINE = args.baseline
            shots.MARKER_TEST = args.marker
            shots.HOLD_TEST = args.hold
            shots.SCORE_TEST = args.score
            shots.VERSION, shots.MC_DIR = driver.VERSION, mixed.GAME
            driver.run_case(shots, folder, case, fabric=case in ('inf', 'inf-short'))


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    main()
