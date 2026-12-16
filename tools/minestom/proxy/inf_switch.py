"""Exercise one Fabric client across two disposable Velocity backends on loopback (macOS)."""
import argparse
from contextlib import ExitStack
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import signal
import subprocess
import tempfile
import time
from types import SimpleNamespace

from PIL import Image
import mixed
from ui_proxy import sandbox

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
PROXY, GAME, PEER, CONTROL = 27171, 27172, 27173, 27174
PORTS = (PROXY, GAME, PEER, CONTROL)
VELOCITY = ROOT / 'build/proxy/input/velocity-4.4.0-1.jar'
INSTALL = ROOT / 'platform/minestom/build/install/craftov'


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def read(file):
    return file.read_text(errors='replace')


def stop(child, command):
    if child.poll() is None:
        try:
            child.communicate(command, timeout=20)
        except (BrokenPipeError, subprocess.TimeoutExpired):
            mixed.stop_child(child)


def start(cleanup, shots, folder, args, port, ready, allowed=(), **env):
    log = folder / 'console.log'
    with log.open('xb') as output:
        child = subprocess.Popen(['/usr/bin/sandbox-exec', '-p', sandbox(*allowed), *args], cwd=folder,
                                 env=dict(PATH=os.environ['PATH'], LANG='en_US.UTF-8', HOME=str(folder),
                                          TMPDIR=str(folder), JAVA_TOOL_OPTIONS='-Djava.awt.headless=true', **env),
                                 stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
    cleanup.callback(stop, child, b'shutdown\n' if port == PROXY else b'stop\n')
    deadline = time.monotonic() + 45
    while ready not in read(log):
        require(child.poll() is None and time.monotonic() < deadline, f'Start failed, see {log}')
        time.sleep(.1)
    require(shots.listener_pid(port) == child.pid and shots.process_cwd(child.pid) == folder,
            f'Unexpected listener on {port}')
    return child


def setup(cleanup, shots, run, name, hidden):
    game, peer, proxy = (run / k for k in ('game', 'peer', 'proxy'))
    for folder in game, peer, proxy:
        folder.mkdir()
    secret = proxy / 'forwarding.secret'
    cleanup.callback(secret.unlink, missing_ok=True)
    secret.write_text(secrets.token_hex(32))
    secret.chmod(0o600)
    (proxy / 'velocity.toml').write_text(f'''config-version = "2.9"
bind = "127.0.0.1:{PROXY}"
online-mode = false
force-key-authentication = false
player-info-forwarding-mode = "MODERN"
forwarding-secret-file = "forwarding.secret"
[servers]
craftov-test = "127.0.0.1:{GAME}"
plain = "127.0.0.1:{PEER}"
try = ["craftov-test"]
[forced-hosts]
[advanced]
login-ratelimit = 0
enable-reuse-port = false
[query]
enabled = false
[metrics]
enabled = false
''')
    uid = shots.offline_uuid(name)
    profile = game / 'minestom-data/players' / (uid + '.json')
    profile.parent.mkdir(parents=True)
    profile.write_text(json.dumps(dict(uuid=uid, name=name, tutorialDone=True, briefed=True)))
    libs = str(INSTALL / 'lib/*')
    subprocess.run(['javac', '-J-Djava.awt.headless=true', '-proc:none', '-cp', libs, '-d', peer,
                    HERE / 'InfSwitchPeer.java'], check=True, cwd=peer)
    plugin = run / 'filter'
    plugin.mkdir()
    (proxy / 'plugins/bStats').mkdir(parents=True)
    (proxy / 'plugins/bStats/config.txt').write_text('enabled=false\n')
    (plugin / 'velocity-plugin.json').write_text(json.dumps(dict(id='inf-switch-filter', name='SwitchFilter',
                                                               version='1', main='fixture.InfSwitchCommands')))
    subprocess.run(['javac', '-J-Djava.awt.headless=true', '-proc:none', '-cp', VELOCITY, '-d', plugin,
                    HERE / 'InfSwitchCommands.java'], check=True, cwd=plugin)
    subprocess.run(['jar', '-J-Djava.awt.headless=true', 'cf', proxy / 'plugins/filter.jar',
                    'velocity-plugin.json', 'fixture'], check=True, cwd=plugin)
    forwarded = dict(CRAFTOV_FORWARDING_FILE=str(secret))
    plain = start(cleanup, shots, peer, ['/usr/bin/java', '-cp', libs + os.pathsep + '.', 'InfSwitchPeer'],
                  PEER, 'PEER READY', **forwarded)
    craftov = start(cleanup, shots, game, [INSTALL / 'bin/craftov'], GAME, f'127.0.0.1:{GAME} maps=',
                    CRAFTOV_AUTH='velocity', CRAFTOV_TEST_MAPS='true', CRAFTOV_PORT=str(GAME),
                    CRAFTOV_CONTENT=str(ROOT / 'build/world-content'), CRAFTOV_WAIT_SECONDS='3', **forwarded)
    gateway = start(cleanup, shots, proxy, ['/usr/bin/java', '-Dterminal.jline=false', '-Dterminal.ansi=false',
                    '-Djava.net.preferIPv4Stack=true', '-jar', VELOCITY], PROXY, 'Done (', (GAME, PEER),
                    INF_HIDE_COMMANDS=str(hidden).lower())
    return (plain, craftov, gateway), profile


def exercise(shots, session, run, profile, hidden):
    log = shots.GAME_DIR / 'client-console.log'
    peer = run / 'peer/console.log'

    def expect(marker, offset=0):
        session.wait_until(lambda: marker in read(log)[offset:], 45, marker)

    def check_trace(states, count):
        debug = re.findall(r'^\d\d:\d\d:\d\d\.\d{3} \[Render thread/DEBUG\] (.*)$', read(log), re.M)
        phases = [line.split(' -> ')[1] for line in debug if line.startswith('Received craftov:state ')]
        require(debug.count('Replied to craftov:hello 1') == count and debug.count('Enabled INF HUD v1') == count,
                'Unexpected hello or HUD negotiation count')
        require(debug.count('Enabled local Craftov search models v2 (v1 fallback)') == count, 'Incorrect model negotiation count')
        require([phase for phase in phases if phase != 'null'] == states, f'Unexpected states {phases}')
        require(not any('Sent craftov:proof' in line for line in debug), 'Unexpected competition proof')

    def shot(tag):
        session.park_mouse()
        time.sleep(.4)
        with Image.open(session.shot(tag)) as frame:
            require(frame.size == (1280, 720), 'Unexpected framebuffer size')
            return frame.convert('RGB')

    def badge(frame):
        return dict((rgb, n) for n, rgb in frame.crop((820, 0, 1280, 148)).getcolors(460 * 148)).get((112, 230, 206), 0)

    def editor(frame):
        return all(frame.getpixel(point) == (255, 199, 88) for point in [(66, 86), (62, 90)])

    def inventory(frame, key):
        # Vanilla's three-row chest is four physical pixels taller than the shulker artwork.
        bottom = 691 if key == 'm' else 687
        return all(frame.getpixel((640, y)) == (0, 0, 0) for y in (24, 25, bottom - 1, bottom))

    def shortcut(tag, key):
        session.key(key, gap=.55)
        frame = shot(tag + '-' + key)
        require(editor(frame) if key == 'k' else inventory(frame, key), f'Missing {tag} {key} screen')
        session.key('Escape', gap=.45)

    expect('独立测试档案')
    expect('Enabled INF HUD v1')
    time.sleep(11)
    session.clear_chat()
    check_trace(['LOBBY'], 1)
    require(badge(shot('before')) > 20, 'Missing original lobby badge')
    for key in 'mbk':
        shortcut('before', key)
    print('PASS initial Craftov lobby, compact M/B and K', flush=True)

    offset = len(read(log))
    session.cmd('server plain')
    expect('INF-PEER-READY', offset)
    time.sleep(2.5)
    session.clear_chat()
    for key in ('', 'm', 'b', 'k'):
        if key:
            session.key(key, gap=.55)
        frame = shot('plain' + ('-' + key if key else ''))
        require(not badge(frame) and not editor(frame) and not inventory(frame, "m") and not inventory(frame, "b"), f'Craftov UI on plain peer after {key}')
    offset = len(read(log))
    session.cmd('probe')
    expect('INF-PEER-ACK', offset)
    require(read(peer).count('PEER PROBE') == 1 and 'PEER UNEXPECTED' not in read(peer), 'Unexpected peer traffic')
    check_trace(['LOBBY'], 1)
    print('PASS plain backend, no Craftov badge, M/B commands, K editor or plugin messages', flush=True)

    offset = len(read(log))
    session.cmd('server craftov-test')
    expect('独立测试档案', offset)
    expect('Enabled INF HUD v1', offset)
    time.sleep(2)
    session.clear_chat()
    require(badge(shot('returned')) > 20, 'Missing returned lobby badge')
    check_trace(['LOBBY', 'LOBBY'], 2)
    for key in 'mbk':
        shortcut('returned', key)
    print('PASS same client returned, fresh hello, HUD, compact M/B and K', flush=True)

    offset = len(read(log))
    session.cmd('cv queue proving NORMAL')
    expect('行动 #', offset)
    time.sleep(2)
    session.clear_chat()
    check_trace(['LOBBY', 'LOBBY', 'QUEUE', 'RAID'], 2)
    require(json.loads(profile.read_text()).get('activeRaid'), 'No active deployment')
    shot('raid')
    shortcut('raid', 'b')
    shortcut('raid', 'k')
    offset = len(read(log))
    session.cmd('cv leave confirm')
    expect('行动结算', offset)
    time.sleep(1)
    session.key('Escape', gap=.6)
    if hidden:
        # Vanilla asks for confirmation of the settlement's now-undeclared /cv ui close action.
        # Only accept this known test-dialog transition. Discard its per-window token screenshot.
        confirm = shot('confirm')
        require(all(confirm.getpixel((x, y)) == (0, 0, 0) for x, y in ((34, 487), (330, 457), (941, 457)))
                and (252, 252, 84) in confirm.crop((340, 330, 990, 360)).get_flattened_data(), 'Expected hidden /cv ui confirmation')
        (shots.OUT / 'confirm.png').unlink()
        session.mouse_to(320, 500)
        session.xdo('click', '1')
        time.sleep(.6)
    session.clear_chat()
    time.sleep(1)
    require(badge(shot('lobby')) > 20, 'Missing post-raid lobby badge')
    check_trace(['LOBBY', 'LOBBY', 'QUEUE', 'RAID', 'LOBBY'], 2)
    saved = json.loads(profile.read_text())
    require(not saved.get('activeRaid') and len(saved['reports']) == 1, 'Unexpected report count')
    require('PEER UNEXPECTED' not in read(peer) and read(peer).count('PEER LEFT') == 1, 'Unexpected peer activity')
    require(not (shots.GAME_DIR / 'inf-event').exists(), 'Unexpected device registration')
    print('PASS same-backend queue, raid, B/K and lobby without a third hello, one settlement', flush=True)


def check_switches(run, hidden):
    proxy = read(run / 'proxy/console.log')
    client = read(run / 'client/client-console.log')
    links = re.findall(r'\[server connection\] \w+ -> ([a-z-]+) has connected', proxy)
    require(links == ['craftov-test', 'plain', 'craftov-test'], f'Unexpected backend sequence {links}')
    require(len(re.findall(r'\[connected player\] .* has connected', proxy)) == 1, 'Expected one client connection')
    visible = str(not hidden).lower()
    for server, count, flag in [('plain', 1, 'false'), ('craftov', 2, visible)]:
        marker = f'SWITCH TREE {server} cv={visible} craftov={flag} sdz={flag}'
        require(proxy.count(marker) >= count, f'Expected {count} command trees for {server}')
    require(client.count('[Render thread/DEBUG] INF joined PLAY') == 3, 'Unexpected PLAY transitions')
    require(client.count('DEBUG] INF created PLAY handler') == 3, 'Expected three distinct PLAY handlers')
    print('PASS one frontend, three backend joins, three PLAY handlers,', 'hidden commands' if hidden else 'shared /cv')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--hidden', action='store_true', help='Remove all Craftov command declarations on both servers')
    args = parser.parse_args()
    shots = mixed.load_shots()
    require(shots.MACOS and not os.getenv('SHOTS_JOIN') and (ROOT / '.git').is_file(), 'Use an independent macOS worktree')
    require(not any(shots.listener_pid(p) for p in PORTS), 'A fixture port is busy')
    require(hashlib.sha256(VELOCITY.read_bytes()).hexdigest() == '4a0961a649e969fb900b34402d4433dc8dc6e76b17f3b0b8e6c6f984e421c7ea',
            'Unexpected Velocity build')
    shots.VERSION = '1.21.11'
    jar = mixed.GAME / 'versions/1.21.11/1.21.11.jar'
    require(hashlib.sha1(jar.read_bytes()).hexdigest() == mixed.VERSIONS[shots.VERSION], 'Unexpected client')
    mixed.CONTROL = CONTROL
    run = Path(tempfile.mkdtemp(prefix='inf-switch-', dir=ROOT / 'build'))
    print(run, flush=True)
    shots.MC_DIR, shots.GAME_DIR = mixed.GAME, run / 'client'
    shots.AGENT_DIR, shots.OUT = run / 'agent', run / 'shots'
    shots.OPTIONS['forceUnicodeFont'] = 'true'
    name = 'Trip' + secrets.token_hex(4)
    wrapper = run / 'local-java'
    wrapper.write_text(f"#!/bin/sh\nexec /usr/bin/sandbox-exec -p '{sandbox(PROXY)}' /usr/bin/java \"$@\"\n")
    wrapper.chmod(0o700)
    cfg = SimpleNamespace(java=str(wrapper), name=name, size='1280x720', lang='zh_cn', port=PROXY,
                          gui_scale=0, managed_group=True)
    with ExitStack() as cleanup:
        try:
            services, profile = setup(cleanup, shots, run, name, args.hidden)
            state = {}
            cleanup.callback(lambda: mixed.stop_child(state.get('child')))
            mixed.launch_glfw(shots, cfg, state, fabric=True)
            exercise(shots, shots.Session(cfg, None, state['agent']), run, profile, args.hidden)
        finally:
            signal.pthread_sigmask(signal.SIG_BLOCK, {signal.SIGINT, signal.SIGTERM})
    check_switches(run, args.hidden)
    require(all(child.returncode == 0 for child in services), 'A service did not shut down cleanly')
    require(not any(shots.listener_pid(p) for p in PORTS), 'Listener still running')
    print('PASS isolated client and services closed', shots.OUT)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    main()
