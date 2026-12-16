"""Capture only a disposable Minecraft JVM's OpenAL Soft wave output on Apple Silicon."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import secrets
import shlex
import signal
import subprocess
import sys
import tempfile
import time
from types import SimpleNamespace
import zipfile

import mixed
from audio_pcm import analyse
from ui_proxy import sandbox
from practice_trace import enable_trace, observe, trace

ROOT = mixed.ROOT
CACHE = mixed.GAME
VERSION = '1.21.11'
SERVER, PACK, CONTROL = 27910, 27911, 27912
LIBRARY = '0f2d689195d456ba3a37a80a2168d3c9aafe2b5455e1a5ecb2ad38294c061e86'
NATIVES = 'libraries/org/lwjgl/lwjgl-openal/3.3.3/lwjgl-openal-3.3.3-natives-macos-arm64.jar'
NO_AUDIO = '(deny mach-lookup (global-name-prefix "com.apple.audio.") (global-name-prefix "com.apple.coreaudio."))'


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def digest(path, name='sha256'):
    return hashlib.new(name, path.read_bytes()).hexdigest()


def wave_env(folder):
    # Never append a comma to the driver list: that permits other compiled-in backends.
    require(folder.resolve(strict=True) == folder and (ROOT / 'build') in folder.parents,
            'Expected a local non-symlink test directory')
    config = folder / 'alsoft.conf'
    audio = folder / 'mix.wav'
    for path in (audio, folder / 'openal.log'):
        require(not path.exists() and not path.is_symlink(), 'Wave destination must be fresh')
    with config.open('x') as out:
        out.write('[general]\ndrivers = wave\nfrequency = 44100\nchannels = stereo\n'
                  'sample-type = int16\nhrtf = false\n[wave]\nfile = ' + str(audio) + '\n')
    return dict(PATH='/usr/bin:/bin', LANG='en_US.UTF-8', HOME=str(folder), TMPDIR=str(folder),
                XDG_CONFIG_HOME=str(folder), ALSOFT_DRIVERS='wave', ALSOFT_CONF=str(config),
                ALSOFT_LOGLEVEL='3', ALSOFT_LOGFILE=str(folder / 'openal.log'))


def audit(text, active=False):
    enabled = re.findall(r'Initialized backend "([^"]+)"', text)
    sinks = re.findall(r'Added "([^"]+)" for playback', text)
    require(enabled == ['wave'] and sinks == ['wave'], f'Unsafe backend list {enabled}, {sinks}')
    require('No capture backend available!' in text and 'for capture' not in text, 'Unexpected capture backend')
    require('Opening capture device' not in text, 'Unexpected capture request')
    opened = re.findall(r'Opening playback device "([^"]+)"', text)
    created = re.findall(r'Created device \S+, "([^"]+)"', text)
    require(all(name == 'Wave File Writer' for name in opened + created), 'Unexpected device')
    if active:
        require(opened and opened == created, 'Expected only WAV devices, including after a resource reload')
        formats = re.findall(r'Post-reset: ([^\r\n]*)', text)
        require(len(formats) >= len(created) and all(f.startswith('Stereo, Int16, 44100hz,') for f in formats),
                'Unexpected device format')
    else:
        require(not opened and not created, 'Preflight must not open a device')
    return len(created)


def preflight(run):
    folder = run / 'preflight'
    folder.mkdir()
    path = folder / 'libopenal.dylib'
    with zipfile.ZipFile(CACHE / NATIVES) as source:
        binary = source.read('macos/arm64/org/lwjgl/openal/libopenal.dylib')
    require(hashlib.sha256(binary).hexdigest() == LIBRARY, 'Unverified OpenAL Soft native')
    path.write_bytes(binary)
    path.chmod(0o500)
    # Do not open even the default playback device. Query the pinned library under exactly
    # the driver restriction that will apply to the client, in a new networkless process.
    probe = '''import ctypes,sys
lib=ctypes.CDLL(sys.argv[1])
get=lib.alcGetString
get.argtypes=[ctypes.c_void_p,ctypes.c_int]
get.restype=ctypes.c_char_p
print((get(None,0x1013) or b'').decode())'''
    command = ['/usr/bin/sandbox-exec', '-p', '(version 1)(allow default)(deny network*)' + NO_AUDIO,
               sys.executable, '-IB', '-c', probe, path]
    check = subprocess.run(command, cwd=folder, env=wave_env(folder), check=True,
                           capture_output=True, text=True, timeout=12)
    require(check.stdout.strip() == 'Wave File Writer', 'Wave-only output unavailable; refusing to start')
    audit((folder / 'openal.log').read_text())
    print('PASS wave-only preflight, no capture backend', flush=True)
    return path


def wrapper(run, native, packed):
    # mixed.launch_glfw normally forces null. Replace only this child's environment, never
    # the desktop environment, shared launcher or global OpenAL configuration.
    require(digest(native) == LIBRARY, 'Changed native after preflight')
    env = wave_env(run)
    policy = sandbox(SERVER, PACK) if packed else sandbox(SERVER)
    command = ['/usr/bin/sandbox-exec', '-p', policy + NO_AUDIO, '/usr/bin/env', '-i',
               *[f'{k}={v}' for k, v in env.items()], '/usr/bin/java',
               '-XX:ActiveProcessorCount=4', '-Dorg.lwjgl.openal.libname=' + str(native)]
    script = run / 'wave-java'
    with script.open('x') as out:
        out.write('#!/bin/sh\nexec ' + shlex.join(command) + ' "$@"\n')
    script.chmod(0o700)
    return script


def continuous(session, run, mark, packed):
    mark('series')
    start = time.monotonic()

    def until(seconds):
        time.sleep(max(0, start + seconds - time.monotonic()))

    with observe(run, start) as receipts:
        if packed:
            with session.mouse(1):
                until(.36)
        else:
            # The plain client can emit only one event on a hold. Use distinct native presses.
            for step in range(3):
                until(.28 * step)
                session.xdo('click', '1')
        until(3.1)
    mark('series_end')
    (run / 'receipts.json').write_text(json.dumps(receipts, indent=2) + '\n')
    print('Series receipts', receipts, flush=True)
    require(len(receipts) >= 2 and [h['number'] for h in receipts] == list(range(1, len(receipts) + 1)),
            'Expected multiple consecutive confirmations in a fresh practice session')


def exercise(run, case, server, state, native, pack, shots, mode):
    fabric = case == 'inf'
    packed = case != 'plain'
    name = 'Mix' + secrets.token_hex(4)
    shots.VERSION = VERSION
    shots.MC_DIR, shots.CACHE = CACHE, run
    shots.GAME_DIR, shots.AGENT_DIR, shots.OUT = run / 'client', run / 'agent', run / 'shots'
    shots.OPTIONS = dict(shots.OPTIONS, soundCategory_master='0.65', soundCategory_music='0.0', maxFps='45')
    cfg = SimpleNamespace(port=SERVER, java=str(wrapper(run, native, packed)), size='1280x720',
                          lang='zh_cn', gui_scale=3, name=name, managed_group=True)
    mixed.launch_glfw(shots, cfg, state, fabric=fabric)
    session = shots.Session(cfg, None, state['agent'])
    console = shots.GAME_DIR / 'client-console.log'
    audio = run / 'mix.wav'
    log = run / 'openal.log'

    def chat():
        return console.read_text(errors='replace')

    def wait(predicate, what, timeout=12):
        end = time.monotonic() + timeout
        while not predicate():
            require(server.poll() is None and state['child'].poll() is None, 'Unexpected client/server exit')
            require(time.monotonic() < end, 'Timed out waiting for ' + what)
            time.sleep(.05)

    wait(lambda: log.exists() and audio.exists() and audio.stat().st_size > 4096, 'offline mixer', 45)
    audit(log.read_text(errors='replace'), active=True)
    wait(lambda: '独立测试档案' in chat(), 'temporary account', 65)
    if packed:
        wait(lambda: f'player={name} status=SUCCESSFULLY_LOADED' in (run / 'server.log').read_text()
             and shots.pack_state(chat())[0] == 'applied', 'server pack', 65)
        downloads = shots.GAME_DIR / 'downloads'
        record = json.loads((downloads / 'log.json').read_text().splitlines()[-1])
        require(record['url'] == f"http://127.0.0.1:{PACK}/craftov-{record['hash']}.zip" and
                record['hash'] == digest(pack, 'sha1') == digest(downloads / record['file']['name'], 'sha1'),
                'Mismatched client ZIP')
    else:
        downloads = shots.GAME_DIR / 'downloads/log.json'
        require('server/00000000/' not in chat() and (not downloads.exists() or not downloads.read_text().strip()),
                'Unexpected pack on plain client')
    if fabric:
        from inf_fixture import verify_trace
        verify_trace(chat(), 'LOBBY')
    time.sleep(7)
    session.key('Escape')
    time.sleep(.65)
    session.clear_chat()
    if mode != 'peers':
        session.cmd('cv range')
        wait(lambda: '已进入个人靶场' in chat(), 'solo practice', 20)
        time.sleep(3)
    device_lines = re.findall(r'OpenAL initialized on device ([^\r\n]+)', chat())
    require(device_lines and set(device_lines) == {'Wave File Writer'}, 'Client did not select the wave writer')
    checks = audit(log.read_text(errors='replace'), active=True)
    require(len(device_lines) == checks, 'Inconsistent game and mixer device logs')
    print('PASS game device', case, flush=True)
    if mode == 'peers':
        from peer_mix import capture
        capture(run, server, session, wait, chat)
    elif mode == 'video':
        from practice_video import capture
        session.clear_chat()
        start = len(chat())
        capture(session, run)
        require('命中复位靶' not in chat()[start:], 'Practice should not flood chat')
        session.cmd('cv leave')
        wait(lambda: '原配装已恢复' in chat()[start:], 'practice exit')
    else:
        audio_controls(run, session, audio, packed, chat, wait)
    require(checks == audit(log.read_text(errors='replace'), active=True), 'Device changed during capture')
    require((run / 'server.log').read_text().count('status=SUCCESSFULLY_LOADED') == int(packed),
            'Unexpected pack state')
    if packed:
        require(shots.pack_state(chat())[0] == 'applied', 'Pack dropped during exercise')


def audio_controls(run, session, audio, packed, chat, wait):
    marks = {}
    inode = audio.stat().st_ino

    def mark(key):
        stat = audio.stat()
        require(stat.st_ino == inode and stat.st_size > max(marks.values(), default=0), 'Wave output stopped or reset')
        marks[key] = stat.st_size
        (run / 'marks.json').write_text(json.dumps(marks, indent=2))

    mark('quiet')
    time.sleep(2.5)
    start = len(trace(run))
    mark('confirmed')
    session.xdo('click', '1')
    wait(lambda: 'FINE 命中复位靶' in trace(run)[start:], 'confirmed practice event')
    time.sleep(2.6)
    session.mouse_to(640, 360)
    time.sleep(.25)
    session.mouse_to(1840, 360)
    time.sleep(.85)
    offset = len(trace(run))
    mark('input')
    session.xdo('click', '1')
    time.sleep(3.1)
    require('命中复位靶' not in trace(run)[offset:] and trace(run)[start:].count('命中复位靶') == 1,
            'Expected exactly one confirmed event')
    mark('end')
    offset = len(chat())
    session.cmd('cv leave')
    wait(lambda: '原配装已恢复' in chat()[offset:], 'practice exit')
    # A new range visit resets the camera and the practice counter via the normal UI.
    time.sleep(1.5)
    offset = len(chat())
    session.cmd('cv range')
    wait(lambda: '已进入个人靶场' in chat()[offset:], 'second solo practice', 20)
    time.sleep(3)
    continuous(session, run, mark, packed)
    session.cmd('cv leave')
    wait(lambda: '原配装已恢复' in chat()[offset:], 'second practice exit')
    print('PASS markers', marks, flush=True)


def run_case(parent, case, native, pack, mode):
    shots = mixed.load_shots()
    mixed.CONTROL = CONTROL
    for port in (SERVER, PACK, CONTROL):
        require(shots.listener_pid(port) is None, f'Busy loopback port {port}')
    run = parent / case
    folder = run / 'server'
    folder.mkdir(parents=True)
    state = {}
    env = dict(PATH=os.environ['PATH'], HOME=str(folder), TMPDIR=str(folder), LANG='en_US.UTF-8',
               JAVA_OPTS='-Djava.awt.headless=true -XX:ActiveProcessorCount=4', CRAFTOV_PORT=str(SERVER),
               CRAFTOV_AUTH='local', CRAFTOV_CONTENT=str(ROOT / 'build/world-content'))
    if mode == 'peers':
        from peer_mix import prepare
        env.update(prepare(ROOT, folder))
    env['JAVA_OPTS'] += ' -Djava.util.logging.config.file=' + enable_trace(folder).name
    if case != 'plain':
        env.update(CRAFTOV_PACK_FILE=str(pack), CRAFTOV_PACK_PORT=str(PACK))
    with (run / 'server.log').open('xb') as output:
        server = subprocess.Popen([parent / 'craftov/bin/craftov'], env=env, cwd=folder,
                                  stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
    try:
        for _ in range(400):
            if f'127.0.0.1:{SERVER} maps=' in (run / 'server.log').read_text(errors='replace'):
                break
            require(server.poll() is None, 'Server stopped during startup')
            time.sleep(.1)
        require(shots.listener_pid(SERVER) == server.pid and shots.process_cwd(server.pid) == folder,
                'Not the temporary server')
        require(shots.listener_pid(PACK) == (server.pid if case != 'plain' else None), 'Wrong pack owner')
        exercise(run, case, server, state, native, pack, shots, mode)
    finally:
        try:
            mixed.stop_child(state.get('child'))
        finally:
            try:
                if server.poll() is None:
                    server.communicate(b'stop\n', timeout=25)
            finally:
                mixed.stop_child(server)
    require(server.returncode == 0, 'Unclean server shutdown')
    opens = audit((run / 'openal.log').read_text(errors='replace'), active=True)
    for port in (SERVER, PACK, CONTROL):
        require(shots.listener_pid(port) is None, f'Listener remains on {port}')
    report = dict(backend='wave', capture_backend=None, device_opens=opens,
                  wave_sha256=digest(run / 'mix.wav'), client=case, pack=case != 'plain')
    if case == 'inf':
        mod, = (run / 'client/mods').glob('inf-client-*.jar')
        report.update(inf=mod.name, inf_sha256=digest(mod))
    if mode == 'peers':
        from peer_mix import analyse as analyse_peers
        report['peers'] = analyse_peers(run, pack)
        print('PASS', case, 'five peer mixes', report['peers'], flush=True)
        return report
    if mode == 'video':
        from practice_video import export
        report['video'] = export(run, CACHE, pack)
        print('PASS', case, report['video'], flush=True)
        return report
    levels = analyse(run, CACHE, None if case == 'plain' else pack)
    report.update(pcm=levels, series_input='hold' if case != 'plain' else 'three clicks')
    print('PASS', case, 'input / confirmation correlations',
          round(levels['input']['primary']['correlation'], 3),
          round(levels['confirmed']['confirm']['correlation'], 3),
          'series onset frames', [e['confirm']['offset_frames'] for e in levels['series']['events']], flush=True)
    return report


def main():
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    parser = argparse.ArgumentParser(description=__doc__)
    scene = parser.add_mutually_exclusive_group()
    scene.add_argument('--video', dest='mode', action='store_const', const='video', help='Record practice video')
    scene.add_argument('--peers', dest='mode', action='store_const', const='peers', help='Check five distance mixes')
    parser.add_argument('--cases', nargs='+', choices=('vanilla', 'inf', 'plain'))
    args = parser.parse_args()
    args.cases = args.cases or (['vanilla', 'inf'] if args.mode else ['vanilla', 'inf', 'plain'])
    require(not args.mode or 'plain' not in args.cases, 'This scenario needs the server pack')
    require(__debug__ and len(set(args.cases)) == len(args.cases), 'Use unique cases and enable assertions')
    require(platform.system() == 'Darwin' and platform.machine() == 'arm64' and (ROOT / '.git').is_file(),
            'Requires an independent Apple Silicon worktree')
    require(not os.getenv('SHOTS_JOIN'), 'Remove external join override')
    require(digest(CACHE / 'versions/1.21.11/1.21.11.jar', 'sha1') == mixed.VERSIONS[VERSION], 'Unexpected client')
    parent = Path(tempfile.mkdtemp(prefix='client-audio-', dir=ROOT / 'build'))
    print(parent, flush=True)
    require(parent.resolve() == parent and parent.parent == ROOT / 'build', 'Expected a local test directory')
    native = preflight(parent)
    pack = parent / 'craftov.zip'
    subprocess.run(['cp', '-cR', ROOT / 'platform/minestom/build/install/craftov', parent / 'craftov'], check=True)
    subprocess.run(['cp', '-c', ROOT / 'build/minestom/pack/craftov.zip', pack], check=True)
    jar = parent / 'craftov/lib/minestom.jar'
    with zipfile.ZipFile(jar) as app:
        require(json.loads(app.read('hud/atlas.json'))['sha1'] == digest(pack, 'sha1'), 'Wrong pack for server')
    for entry in [pack, *(parent / 'craftov').rglob('*')]:
        require(not entry.is_symlink(), 'Unexpected symlink in distribution')
        if entry.is_file():
            entry.chmod(entry.stat().st_mode & ~0o222)
    results = dict(minecraft=VERSION, server_sha256=digest(jar), zip_sha1=digest(pack, 'sha1'),
                   native_sha256=LIBRARY, cases={})
    for case in args.cases:
        results['cases'][case] = run_case(parent, case, native, pack, args.mode)
        (parent / 'summary.json').write_text(json.dumps(results, indent=2) + '\n')


if __name__ == '__main__':
    main()
