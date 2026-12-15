"""Observe real GLFW gestures on vanilla 1.21.11 against an isolated Minestom fixture."""
import hashlib
import os
from pathlib import Path
import re
import secrets
import signal
import subprocess
import sys
import tempfile
import time
from types import SimpleNamespace

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(HERE.parent / 'proxy'))
import mixed

PORT = 26566
mixed.CONTROL = 26567
LIB = ROOT / 'platform/minestom/build/install/craftov/lib'


def main():
    shots = mixed.load_shots()
    if not shots.MACOS or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise RuntimeError('Use the independent macOS worktree with no server override')
    for port in [PORT, mixed.CONTROL]:
        if shots.listener_pid(port) is not None:
            raise RuntimeError(f'Port {port} is busy')
    mc = mixed.GAME
    version = shots.VERSION
    jar = mc / 'versions' / version / f'{version}.jar'
    if hashlib.sha1(jar.read_bytes()).hexdigest() != mixed.VERSIONS[version]:
        raise RuntimeError('Expected vanilla 1.21.11')
    run = Path(tempfile.mkdtemp(prefix='crate-drag-client-', dir=ROOT / 'build'))
    print(run, flush=True)
    shots.MC_DIR, shots.GAME_DIR, shots.AGENT_DIR, shots.OUT = mc, run/'client', run/'agent', run/'shots'
    cfg = SimpleNamespace(java=str(run / 'local-java'), name='Drag' + secrets.token_hex(4), size='1280x960',
                          lang='en_us', port=PORT, gui_scale=4, managed_group=True)
    # The GLFW agent binds its control listener to InetAddress.getLoopbackAddress().
    policy = f'(version 1)(allow default)(deny network-outbound (remote ip "*:*"))(allow network-outbound (remote ip "localhost:{PORT}"))'
    wrapper = run / 'local-java'
    wrapper.write_text(f"#!/bin/sh\nexec /usr/bin/sandbox-exec -p '{policy}' /usr/bin/java \"$@\"\n")
    wrapper.chmod(0o700)
    subprocess.run(['javac', '-J-Djava.awt.headless=true', '-proc:none', '-cp', str(LIB/'*'), '-d', run,
                    HERE/'DragProbe.java', HERE/'ProbeIcons.java'], check=True)
    log = run / 'trace.log'
    with log.open('wb') as out:
        host = subprocess.Popen(['java', '-Djava.awt.headless=true', '-cp', f'{run}:{LIB}/*',
                                 'net.infnetwork.snowball.craftov.minestom.loot.DragProbe'], cwd=run,
                                env=dict(PATH=os.environ['PATH'], HOME=str(run), TMPDIR=str(run), LANG='en_US.UTF-8'),
                                stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT, text=True)
    state = {}
    def wait_for(text, offset=0, timeout=20):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            data = log.read_text(errors='replace')[offset:]
            if text in data:
                return data
            if host.poll() is not None or 'child' in state and state['child'].poll() is not None:
                break
            time.sleep(.05)
        raise RuntimeError(f'Missing {text}, see {run}')

    def step(cmd):
        offset = len(log.read_text())
        host.stdin.write(cmd + '\n')
        host.stdin.flush()
        data = wait_for('STEP ' + cmd, offset)
        time.sleep(.4)
        return data

    try:
        wait_for('READY')
        if shots.listener_pid(PORT) != host.pid or shots.process_cwd(host.pid) != run:
            raise RuntimeError('Unexpected listener')
        mixed.launch_glfw(shots, cfg, state)
        session = shots.Session(cfg, None, state['agent'])
        wait_for('SPAWNED', timeout=55)
        time.sleep(2)
        assert session.link.call('ping').split()[1] == cfg.size

        def gesture(button, name):
            session.mouse_to(*session.slot_center(40, 1))
            time.sleep(.18)
            with session.mouse(button):
                for slot in (40, 41, 42):
                    session.mouse_to(*session.slot_center(slot, 1))
                    time.sleep(.17)
                if name != "control": session.shot(f"{name}-{button}-drag")
            time.sleep(.45)

        def trace(menu, end):
            text = log.read_text().rsplit('STEP ' + menu, 1)[-1]
            print('STEP ' + menu + text, flush=True)
            assert 'STEP ' + end in text, text
            return [(kind, int(button), int(slot), int(window), int(version))
                    for kind, button, slot, window, version in re.findall(
                        r'CLICK (\w+) (\d+) (-?\d+) window=(\d+) revision=(\d+)', text)]

        def choose_crate():
            session.xdo('keydown', 'Shift_L')
            try:
                session.click_slot(0, 1, button=3)
            finally:
                session.xdo('keyup', 'Shift_L')

        # A carry stack has different lore from a crate record, even for the same id.
        step('partial')
        choose_crate()
        step('selected')
        gesture(1, 'partial')
        released = step('released')
        packets = trace('partial', 'released')
        assert 'released cursor=0 slots=[5, 0, 5, 2, 0] crate=[2]' in released
        assert sorted(p[2] for p in packets if p[:2] == ('QUICK_CRAFT', 1)) == [41, 42]
        session.park_mouse()
        session.shot('partial-released')

        for name in ('control', 'carry', 'crate'):
            for button in (1, 3):
                menu = 'control' if name == 'control' else 'search'
                step(menu)
                if name == 'crate':
                    choose_crate()
                else:
                    session.click_slot(0 if name == 'control' else 39, 1)
                selected = step('selected')
                gesture(button, name)
                released = step('released')
                packets = trace(menu, 'released')
                base = 0 if button == 1 else 4
                assert all(p[0] == 'QUICK_CRAFT' for p in packets[1:])
                assert [p[1] for p in packets[1:]] == [base, base+1, base+1, base+2]
                assert sorted(p[2] for p in packets[2:-1]) == [41, 42]
                assert len({p[3:] for p in packets[1:]}) == 1
                left = 1 if button == 1 else 3
                if name == 'control':
                    assert 'selected cursor=5' in selected
                    assert f'released cursor={left}' in released
                    continue
                assert packets[0][:3] == (('QUICK_MOVE', 1, 0) if name == 'crate' else ('PICKUP', 0, 39))
                assert 'selected cursor=0 slots=[5, 0, 0, 0, 0] crate=[5]' in selected
                each = 2 if button == 1 else 1
                slots = [5 if name == 'crate' else left, 0, each, each, 0]
                crate = left if name == 'crate' else 5
                assert f'released cursor=0 slots={slots} crate=[{crate}]' in released
                session.park_mouse()
                time.sleep(.15)
                session.shot(f'{name}-{button}-released')

        step('search')
        session.click_slot(39, 1)
        for n in range(1, 4):
            session.click_slot(39+n, 1, button=3)
            slots = [5-n] + [1]*n + [0]*(4-n)
            assert f'cursor=0 slots={slots}' in step(f'split{n}')
        packets = trace('search', 'split3')
        assert [p[:3] for p in packets] == [('PICKUP', 0, 39)] + [('PICKUP', 1, i) for i in (40, 41, 42)]
        assert len({p[3] for p in packets}) == 1 and len({p[4] for p in packets}) == 4
        session.click_slot(43, 1)
        assert 'cursor=0 slots=[0, 1, 1, 1, 2]' in step('finished')
        step('search')
        choose_crate()
        for n in range(1, 4):
            session.click_slot(39 + n, 1, button=3)
            slots = [5] + [1] * n + [0] * (4 - n)
            assert f'cursor=0 slots={slots} crate=[{5 - n}]' in step(f'pickup{n}')
        packets = trace('search', 'pickup3')
        assert [p[:3] for p in packets] == [('QUICK_MOVE', 1, 0)] + [('PICKUP', 1, i) for i in (40, 41, 42)]
        assert len({p[3] for p in packets}) == 1 and len({p[4] for p in packets}) == 4
        print('PASS vanilla left/right carry and crate drags, empty server cursor, repeated splits and left finish')
    finally:
        if 'child' in state:
            mixed.stop_child(state['child'])
        if host.poll() is None:
            host.stdin.write('stop\n')
            host.stdin.flush()
            try:
                host.wait(timeout=12)
            finally:
                mixed.stop_child(host)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    main()
