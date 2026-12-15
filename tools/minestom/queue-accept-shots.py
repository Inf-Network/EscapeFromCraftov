"""Exercise the waiting recipient's dialog with a local vanilla client and a Mineflayer inviter."""
import argparse
from contextlib import ExitStack
import hashlib
import json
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

PORT, PACK, mixed.CONTROL = 27107, 27108, 27109
INVITER = '''
const [path, port, username, target] = process.argv.slice(1)
const bot = require(path).createBot({ host: '127.0.0.1', port: Number(port), version: '1.21.11', username, auth: 'offline' })
bot.on('messagestr', line => {
  console.log(line)
  if (line.includes('独立测试档案')) bot.chat('/party invite ' + target)
})
'''


def main(plain):
    shots = mixed.load_shots()
    if not __debug__ or not shots.MACOS or not (ROOT / '.git').is_file() or os.getenv('SHOTS_JOIN'):
        raise RuntimeError('Use a linked macOS worktree, assertions enabled, no server override')
    ports = PORT, PACK, mixed.CONTROL
    assert not any(shots.listener_pid(port) for port in ports)
    shots.VERSION = version = '1.21.11'
    jar = mixed.GAME / 'versions' / version / (version + '.jar')
    assert hashlib.sha1(jar.read_bytes()).hexdigest() == mixed.VERSIONS[version]
    run = Path(tempfile.mkdtemp(prefix='waiting-', dir=ROOT / 'build'))
    print(run, flush=True)
    shots.MC_DIR, shots.GAME_DIR = mixed.GAME, run / 'client'
    shots.AGENT_DIR, shots.OUT = run / 'agent', run / 'shots'
    shots.OPTIONS['forceUnicodeFont'] = 'true'
    viewer, inviter = 'Cloud' + secrets.token_hex(3), 'River' + secrets.token_hex(3)
    players = run / 'minestom-data/players'
    players.mkdir(parents=True)
    for name in (viewer, inviter):
        uid = shots.offline_uuid(name)
        (players / (uid + '.json')).write_text(json.dumps(dict(name=name, uuid=uid, tutorialDone=True,
            briefed=True, receivedStarter=True, level=8, money=150000)))
    wrapper = run / 'local-java'
    wrapper.write_text(f"#!/bin/sh\nexec /usr/bin/sandbox-exec -p '{sandbox(PORT, PACK)}' /usr/bin/java \"$@\"\n")
    wrapper.chmod(0o700)
    cfg = SimpleNamespace(java=str(wrapper), name=viewer, size='1280x720', lang='zh_cn', port=PORT,
                          gui_scale=0, managed_group=True)
    launcher = ROOT / 'platform/minestom/build/install/craftov/bin/craftov'
    log, peer = run / 'server.log', run / 'inviter.log'
    env = dict(PATH=os.environ['PATH'], HOME=str(run), TMPDIR=str(run), LANG='en_US.UTF-8')
    pack = {} if plain else dict(CRAFTOV_PACK_FILE=str(ROOT / 'build/minestom/pack/craftov.zip'), CRAFTOV_PACK_PORT=str(PACK))
    state = {}
    server = bot = None

    def stop_server():
        if server and server.poll() is None:
            try:
                server.communicate(b'stop\n', timeout=20)
            finally:
                mixed.stop_child(server)

    try:
        with log.open('wb') as out:
            server = subprocess.Popen([launcher], cwd=run, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT,
                env=dict(env, JAVA_OPTS='-Djava.awt.headless=true', CRAFTOV_AUTH='local', CRAFTOV_PORT=str(PORT),
                         CRAFTOV_WAIT_SECONDS='45', CRAFTOV_CONTENT=str(ROOT / 'build/world-content'), **pack))
        for _ in range(300):
            if server.poll() is not None or f'127.0.0.1:{PORT} maps=' in log.read_text():
                break
            time.sleep(.1)
        assert shots.listener_pid(PORT) == server.pid and shots.process_cwd(server.pid) == run
        if not plain:
            assert shots.listener_pid(PACK) == server.pid
        mixed.launch_glfw(shots, cfg, state)
        session = shots.Session(cfg, None, state['agent'])
        client = shots.GAME_DIR / 'client-console.log'

        def expect(message):
            session.wait_until(lambda: message in client.read_text(errors='replace'), 30, message)

        expect('独立测试档案')
        if not plain:
            session.wait_until(lambda: 'status=SUCCESSFULLY_LOADED' in log.read_text(), 45, 'pack loaded')
        time.sleep(10)
        session.cmd('cv queue proving NORMAL solo')
        expect('已加入匹配')
        assert shots.listener_pid(PORT) == server.pid
        with peer.open('wb') as out:
            bot = subprocess.Popen(['node', '-e', INVITER, ROOT / 'tools/bot/node_modules/mineflayer', str(PORT), inviter, viewer],
                cwd=run, stdout=out, stderr=subprocess.STDOUT, env=env)
        expect(inviter + ' 邀请你加入小队')
        session.clear_chat()
        session.cmd('party')
        time.sleep(.65)
        session.park_mouse()
        waiting = session.shot('waiting')
        with Image.open(waiting) as image:
            assert image.size == (1280, 720)
        # Left button, two columns at GUI scale 4. A three-line roster fits above it.
        session.mouse_to(436, 488)
        time.sleep(.25)
        session.xdo('click', '1')
        expect('已取消自己的单人匹配')
        expect('已加入小队')
        time.sleep(.65)
        session.park_mouse()
        session.shot('joined')
        assert '当前小队人数 2/3' in peer.read_text()
        for file in players.glob('*.json'):
            p = json.loads(file.read_text())
            assert p['money'] == 150000 and not p.get('activeRaid') and not p.get('deployment')
        assert client.read_text(errors='replace').count('已取消自己的单人匹配') == 1
    finally:
        previous = signal.pthread_sigmask(signal.SIG_BLOCK, {signal.SIGINT, signal.SIGTERM})
        try:
            with ExitStack() as cleanup:
                cleanup.callback(stop_server)
                cleanup.callback(mixed.stop_child, bot)
                cleanup.callback(mixed.stop_child, state.get('child'))
        finally:
            signal.pthread_sigmask(signal.SIG_SETMASK, previous)
    assert server.returncode == 0 and not any(shots.listener_pid(port) for port in ports)
    print('PASS waiting solo accepts in-game, party of two, no fee, listeners released')


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    parser = argparse.ArgumentParser()
    parser.add_argument('--plain', action='store_true')
    main(parser.parse_args().plain)
