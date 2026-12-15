"""Offline INF title-screen screenshots, using the private macOS GLFW input bridge.

python3 -B client/tools/inf_home_shots.py --size 1280x720 click:32,15 shot:panel esc shot:back
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import signal
import sys
import tempfile
import time
from types import SimpleNamespace
from zipfile import ZipFile

from PIL import Image, ImageChops

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools/minestom/proxy'))
import mixed


def parse_steps(parser, steps, height):
    names = {'home'}
    result = []
    for raw in steps:
        op, _, arg = raw.partition(':')
        if op in ('click', 'move') and re.fullmatch(r'\d{1,3},\d{1,3}', arg):
            x, y = map(int, arg.split(','))
            if x < 320 and y < height:
                result.append((op, (x, y)))
                continue
        elif op == 'shot' and re.fullmatch(r'[a-zA-Z0-9_-]{1,60}', arg) and arg.lower() not in names:
            names.add(arg.lower())
            result.append((op, arg))
            continue
        elif raw == 'esc':
            result.append((op, None))
            continue
        elif op == 'wait' and re.fullmatch(r'\d{1,2}(?:\.\d{1,3})?', arg):
            result.append((op, float(arg)))
            continue
        parser.error(f'Invalid step or duplicate screenshot name: {raw}')
    return result


def exercise_steps(height):
    # Park off the panel before each capture so hover highlights do not mask changes.
    footer, density, confirm = height - 29, height - 73, height - 27
    return [
        'click:32,15', 'move:1,1', 'shot:panel',
        f'click:160,{footer}', 'move:1,1', 'shot:bindings', 'esc', 'move:1,1', 'shot:from-bindings',
        f'click:258,{footer}', 'move:1,1', 'shot:preview', f'click:62,{density}', 'move:1,1', 'shot:changed',
        'esc', 'move:1,1', 'shot:discarded', f'click:258,{footer}', 'move:1,1', 'shot:restored',
        f'click:62,{density}', f'click:160,{density}', f'click:258,{density}', 'move:1,1', 'shot:draft',
        f'click:258,{confirm}', 'move:1,1', 'shot:saved', f'click:258,{footer}', 'move:1,1', 'shot:reopened',
        f'click:62,{density}', 'move:1,1', 'shot:cancel-draft',
        f'click:160,{confirm}', 'move:1,1', 'shot:cancelled',
        f'click:258,{footer}', 'move:1,1', 'shot:after-cancel', 'esc', 'move:1,1', 'shot:final-panel',
        f'click:62,{footer}', 'move:1,1', 'shot:returned',
    ]


def verify(run, height, remap):
    def frame(name):
        with Image.open(run / 'shots' / (name + '.png')) as image:
            return image.convert('RGB')

    def area(img, x, y, w, h):
        return img.crop((4 * x, 4 * y, 4 * (x + w), 4 * (y + h)))

    def same(a, b):
        return ImageChops.difference(a, b).getbbox() is None

    def check(condition, message):
        if not condition:
            raise RuntimeError(message)

    panel = frame('panel')
    # Exclude the translucent backdrop and compare only the opaque content.
    for name in ('from-bindings', 'discarded', 'saved', 'cancelled', 'final-panel'):
        check(same(area(panel, 8, 8, 304, height - 16), area(frame(name), 8, 8, 304, height - 16)),
              'Expected to return to the INF panel from ' + name)
    for name in ('home', 'returned'):
        check(frame(name).getpixel((26, 44)) == (255, 199, 88), 'Missing INF shortcut on ' + name)
    check(not same(area(panel, 8, 8, 304, height - 16), area(frame('bindings'), 8, 8, 304, height - 16)),
          'Key binding screen did not open')
    check(panel.getpixel((4 * 218, 4 * (height - 30))) == (111, 227, 183), 'Missing HUD settings button')
    keys = area(panel, 112, height - (81 if height == 180 else 92), 96, 36)
    amber = sum(1 for pixel in keys.getdata() if pixel == (255, 199, 88))
    check((amber > 10) == remap, 'Unexpected unbound cargo key indication')
    def values(name):
        # Keyboard focus stays on the last edited tile after the mouse leaves.
        # Compare the foreground of each value independently, not the highlight.
        image = frame(name)
        result = []
        for left in (21, 120, 219):
            tile = area(image, left, height - 62, 74, 13)
            glyphs = bytes(pixel == (244, 247, 246) for pixel in tile.getdata())
            check(sum(glyphs) > 30, 'Missing HUD value on ' + name)
            result.append(glyphs)
        return result

    original, changed, draft = values('preview'), values('changed'), values('draft')
    check(original[0] != changed[0] and original[1:] == changed[1:], 'Density edit changed the wrong values')
    check(original == values('restored'), 'Escape did not discard the draft')
    check(all(old != new for old, new in zip(original, draft)), 'One or more controls did not change')
    check(draft == values('reopened'), 'Saved settings did not survive reopening')
    cancelled = values('cancel-draft')
    check(cancelled[0] != draft[0] and cancelled[1:] == draft[1:], 'No distinct draft before Cancel')
    check(values('after-cancel') == draft, 'Cancel did not restore the saved values')
    settings = json.loads((run / 'client/config/inf-hud.json').read_text())
    check(settings == dict(density='compact', opacity=100, coordinates=False), 'Unexpected HUD file')
    check(not (run / 'client/servers.dat').exists() and not (run / 'client/inf-event').exists(),
          'An offline menu must not join servers or enroll devices')
    print('PASS title, bindings, cancel, save, reopen and return', height, 'remapped' if remap else 'default')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--size', choices=('1280x720', '1280x960'), default='1280x720')
    parser.add_argument('--port', type=int, choices=range(27111, 27120), default=27111)
    parser.add_argument('--verify', action='store_true', help='Exercise and verify the complete menu flow')
    parser.add_argument('--remap', action='store_true', help='Use a different terminal key and unbind cargo in this disposable game')
    parser.add_argument('--artifacts', type=Path, default=ROOT,
                        help='Checkout containing the client build and matching cached Fabric API (read only)')
    parser.add_argument('steps', nargs='*', metavar='STEP', help='click:X,Y, move:X,Y, esc, wait:seconds or shot:name')
    args = parser.parse_args()
    height = int(args.size.split('x')[1])
    if args.verify and args.steps:
        parser.error('Cannot combine verification with manual steps')
    steps = parse_steps(parser, exercise_steps(height // 4) if args.verify else args.steps, height // 4)
    shots = mixed.load_shots()
    if not shots.MACOS or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise RuntimeError('Expected an independent macOS worktree without a server override')
    if shots.listener_pid(args.port) is not None:
        raise RuntimeError(f'Control port {args.port} is busy')
    mixed.CONTROL = args.port
    version = '1.21.11'
    jar = mixed.GAME / 'versions' / version / (version + '.jar')
    if hashlib.sha1(jar.read_bytes()).hexdigest() != mixed.VERSIONS[version]:
        raise RuntimeError('Unexpected Minecraft client')
    import inf_fixture
    inf_fixture.ROOT = args.artifacts.resolve(strict=True)
    run = Path(tempfile.mkdtemp(prefix='inf-home-', dir=ROOT / 'build'))
    print(run, flush=True)
    shots.MC_DIR = mixed.GAME
    shots.GAME_DIR = run / 'client'
    shots.AGENT_DIR = run / 'agent'
    shots.OUT = run / 'shots'
    # Without the current data version Minecraft treats symbolic key names as legacy integers.
    with ZipFile(jar) as archive:
        metadata = json.loads(archive.read('version.json'))
    if metadata['id'] != version or not isinstance(metadata['world_version'], int):
        raise RuntimeError('Missing client data version')
    shots.OPTIONS['version'] = str(metadata['world_version'])
    shots.OPTIONS['forceUnicodeFont'] = 'true'
    if args.remap:
        shots.OPTIONS['key_key.inf_client.terminal'] = 'key.keyboard.u'
        shots.OPTIONS['key_key.inf_client.cargo'] = 'key.keyboard.unknown'
    # No game endpoint, DNS, or outbound IP traffic. Only the agent accepts a loopback controller.
    policy = (f'(version 1)(allow default)(deny network*)'
              f'(allow network-bind (local ip "localhost:{args.port}"))'
              f'(allow network-inbound (local ip "localhost:{args.port}"))')
    wrapper = run / 'local-java'
    wrapper.write_text(f"#!/bin/sh\nexec /usr/bin/sandbox-exec -p '{policy}' /usr/bin/java \"$@\"\n")
    wrapper.chmod(0o700)
    cfg = SimpleNamespace(java=str(wrapper), name='Home' + secrets.token_hex(4), size=args.size,
                          lang='zh_cn', gui_scale=0 if height == 720 else 4, managed_group=True)
    state = {}
    try:
        pid = mixed.launch_glfw(shots, cfg, state, fabric=True, quick_play=False)
        if shots.listener_pid(args.port) != pid or shots.process_cwd(pid) != shots.GAME_DIR:
            raise RuntimeError('Unexpected agent process')
        session = shots.Session(cfg, None, state['agent'])
        log = shots.GAME_DIR / 'client-console.log'

        def ready():
            if state['child'].poll() is not None:
                raise RuntimeError(f'Client closed, see {log}')
            output = log.read_text(errors='replace')
            if 'Failed to load options' in output:
                raise RuntimeError(f'Client rejected the temporary options, see {log}')
            return 'blocks.png-atlas' in output

        session.wait_until(ready, 60, 'client resources')
        time.sleep(5)  # Wait for the vanilla resource and title fades.
        session.park_mouse()

        def expected_page(name, image):
            # Never issue a second click until the first transition is visible. Only poll
            # frames, not input: replaying Save here could hide a lost click.
            gold = (255, 199, 88)
            panel = image.getpixel((34, 34)) == (16, 25, 35) and image.getpixel((902, height - 78)) == (111, 227, 183)
            hud = image.getpixel((66, 86)) == gold and image.getpixel((62, 90)) == gold
            title = image.getpixel((26, 44)) == gold
            if name in ('home', 'returned'):
                return title
            if name in ('preview', 'changed', 'restored', 'draft', 'reopened', 'cancel-draft', 'after-cancel'):
                return hud
            if name == 'bindings':
                return not (hud or panel or title) and image.getpixel((902, height - 78)) == (111, 111, 111)
            if name == 'saved' and not (shots.GAME_DIR / 'config/inf-hud.json').is_file():
                return False
            return panel

        saved_settings = None

        def shot(name):
            nonlocal saved_settings
            deadline = time.monotonic() + 5
            while True:
                path = session.shot(name)
                with Image.open(path) as img:
                    if img.size != (1280, height):
                        raise RuntimeError(f'Unexpected framebuffer {img.size}')
                    if not args.verify or expected_page(name, img.convert('RGB')):
                        break
                if time.monotonic() >= deadline:
                    raise RuntimeError(f'Unexpected screen after {name}, see {path}')
                time.sleep(.15)
            if args.verify and name == 'saved':
                saved_settings = (shots.GAME_DIR / 'config/inf-hud.json').read_bytes()
            if args.verify and name in ('cancelled', 'after-cancel'):
                if saved_settings != (shots.GAME_DIR / 'config/inf-hud.json').read_bytes():
                    raise RuntimeError('Cancel replaced the saved configuration')
            if args.verify and name == 'discarded' and (shots.GAME_DIR / 'config/inf-hud.json').exists():
                raise RuntimeError('Escape unexpectedly wrote a HUD file')
            print(f'{path}  logical 320x{height // 4}', flush=True)

        shot('home')
        for op, arg in steps:
            if op == 'shot':
                shot(arg)
            elif op == 'wait':
                time.sleep(arg)
            elif op == 'esc':
                session.key('Escape')
                time.sleep(.55)
            else:
                x, y = arg
                session.mouse_to(x * 4 + 2, y * 4 + 2)
                time.sleep(.22)
                if op == 'click':
                    session.xdo('click', '1')
                    time.sleep(.6)
    finally:
        signal.pthread_sigmask(signal.SIG_BLOCK, {signal.SIGINT, signal.SIGTERM})
        mixed.stop_child(state.get('child'))
    if shots.listener_pid(args.port) is not None:
        raise RuntimeError('Agent port did not close')
    if args.verify:
        verify(run, height // 4, args.remap)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    main()
