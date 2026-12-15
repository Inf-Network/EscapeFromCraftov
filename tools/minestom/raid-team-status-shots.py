"""Inspect the original squad on a local vanilla client, driven entirely inside the client JVM."""
import argparse
import hashlib
import os
from pathlib import Path
import secrets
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
from ui_proxy import sandbox

PORT, PACK, mixed.CONTROL = 27062, 27063, 27064


def run(plain, normal):
    shots = mixed.load_shots()
    if not shots.MACOS or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise RuntimeError('Requires an independent macOS checkout with no join override')
    for port in (PORT, PACK, mixed.CONTROL):
        if shots.listener_pid(port) is not None:
            raise RuntimeError(f'Port {port} is busy')
    shots.VERSION = '1.21.11'
    jar = mixed.GAME / 'versions/1.21.11/1.21.11.jar'
    if hashlib.sha1(jar.read_bytes()).hexdigest() != mixed.VERSIONS[shots.VERSION]:
        raise RuntimeError('Expected the cached vanilla client')
    folder = Path(tempfile.mkdtemp(prefix='team-status-', dir=ROOT / 'build'))
    print(folder, flush=True)
    shots.MC_DIR, shots.GAME_DIR = mixed.GAME, folder / 'client'
    shots.AGENT_DIR, shots.OUT = folder / 'agent', folder / 'shots'
    shots.OPTIONS['forceUnicodeFont'] = 'false' if normal else 'true'
    wrapper = folder / 'local-java'
    wrapper.write_text(f"#!/bin/sh\nexec /usr/bin/sandbox-exec -p '{sandbox(PORT, PACK)}' /usr/bin/java \"$@\"\n")
    wrapper.chmod(0o700)
    size = (1600, 900) if normal else (1280, 720)
    name = 'View' + secrets.token_hex(4)
    cfg = SimpleNamespace(java=str(wrapper), name=name, size='%dx%d' % size, lang='zh_cn', port=PORT,
                          gui_scale=3 if normal else 0, managed_group=True)
    command = ['node', str(HERE / 'raid-team-status-test.js'), '--shots', name]
    if not plain:
        command.append('--packed')
    log = folder / 'peers.log'
    state = {}
    with log.open('xb') as output:
        peers = subprocess.Popen(command, cwd=folder, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
    try:
        def stage(key):
            for _ in range(450):
                if peers.poll() is not None:
                    raise RuntimeError(f'Peer process exited, see {log}')
                for line in log.read_text(errors='replace').splitlines():
                    if line.startswith(f'STAGE {key} '):
                        if shots.listener_pid(PORT) != int(line.split()[2]):
                            raise RuntimeError('Wrong local listener')
                        return
                time.sleep(.1)
            raise TimeoutError(key)

        def done(key):
            peers.stdin.write((key + '\n').encode())
            peers.stdin.flush()

        stage('ready')
        mixed.launch_glfw(shots, cfg, state)
        session = shots.Session(cfg, None, state['agent'])
        client_log = shots.GAME_DIR / 'client-console.log'

        def expect(text):
            session.wait_until(lambda: text in client_log.read_text(errors='replace'), 65, text)

        expect('独立测试档案')
        done('ready')
        stage('invite')
        expect('邀请你加入小队')
        time.sleep(5)
        session.clear_chat()
        session.cmd('party accept')
        expect('已加入小队')
        done('invite')
        expect('行动 #')
        for key in ('live', 'offline', 'final'):
            stage(key)
            time.sleep(.8)
            session.clear_chat()
            session.cmd('cv')
            time.sleep(.8)
            session.park_mouse()
            image = session.shot('team-' + key)
            with Image.open(image) as frame:
                if frame.size != size:
                    raise RuntimeError(f'Wrong frame dimensions {frame.size}')
            session.key('Escape')
            time.sleep(.4)
            done(key)
        if peers.wait(timeout=25):
            raise RuntimeError(f'Peer test failed, see {log}')
    finally:
        mixed.stop_child(state.get('child'))
        peers.stdin.close()
        if peers.poll() is None:
            try:
                peers.wait(timeout=20)
            except subprocess.TimeoutExpired:
                mixed.stop_child(peers)
    print('Captured', shots.OUT)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    parser = argparse.ArgumentParser()
    parser.add_argument('--plain', action='store_true')
    parser.add_argument('--normal', action='store_true')
    args = parser.parse_args()
    run(args.plain, args.normal)
