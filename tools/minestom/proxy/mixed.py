"""Two official vanilla clients in a single private social.js --mixed fixture (macOS)."""
import contextlib
import hashlib
import importlib.util
import json
import os
import re
import secrets
import signal
import subprocess
import sys
import time
from pathlib import Path
from types import SimpleNamespace

import sdl

ROOT = Path(__file__).resolve().parents[3]
GAME = ROOT / 'build/clients/mc'
VERSIONS = {
    '1.21.11': 'ba2df812c2d12e0219c489c4cd9a5e1f0760f5bd',
    '26.1': '191771837687b766537a8c4607cb6fad79c533a1',
    '26.1.1': '377031a9e733ba8ab4d355959a8f6fb8eb707556',
    '26.1.2': '4e618f09a0c649dde3fdf829df443ce0b8831e65',
    '26.2': '2dc72797acbc1b63fc16a11c4ac393605f453754',
    '26.3': 'e877b6a07acd633fb3bb475002175cec036e7b87',
    '26.4': '4c2bf9e253762186ec9d85a4583ace96caa2a82e',
}
PROXY, PACK, CONTROL = 26230, 26176, 26179


def load_shots():
    spec = importlib.util.spec_from_file_location('shots', ROOT / 'tools/shots/shots.py')
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def stop_child(child):
    if child is None or child.poll() is not None:
        return
    child.terminate()
    try:
        child.wait(timeout=5)
    except subprocess.TimeoutExpired:
        child.kill()
        child.wait(timeout=2)


def disconnect_client(session, name, proxy_log):
    # Take a fresh offset for every connection, including a reconnect with the same name.
    offset = proxy_log.stat().st_size
    session.key('Escape')
    time.sleep(.4)
    # Disconnect on the 1600x900, GUI scale 3 pause screen before stopping the JVM.
    session.mouse_to(800, 565)
    time.sleep(.25)
    session.xdo('click', '1')

    def disconnected():
        with proxy_log.open('rb') as log:
            log.seek(offset)
            return any(f'[connected player] {name} ' in line and line.endswith('has disconnected')
                       for line in log.read().decode(errors='replace').splitlines())

    session.wait_until(disconnected, 8, 'clean disconnect')


def launch_glfw(shots, cfg, state, *, fabric=False, quick_play=True):
    # Use the local manifest directly. Never install assets, sign in or consult a launcher profile.
    cp, index = sdl._classpath(GAME, shots.VERSION)
    width, height = cfg.size.split('x')
    game = shots.GAME_DIR
    game.mkdir()
    control = getattr(shots, 'CONTROL_PORT', CONTROL)
    if control not in (CONTROL, CONTROL + 1):
        raise RuntimeError('Unexpected local control port')
    if getattr(shots, 'EVENT_ROUND', False):
        if (not fabric or game.parent.name not in ('0', '1') or game.parent.parent.name != 'client-1.21.11'
                or game.parents[3] != ROOT / 'build/social' or game.name not in ('1', '2', '3')):
            raise RuntimeError('Expected the disposable tournament instance')
        prior = game.parent / str(int(game.name) - 1)
        (prior / 'inf-event').rename(game / 'inf-event')
    if getattr(shots, 'RESTORE_TEST_REGISTRATION', False):
        if not fabric or game.name != 'rejoin-1.21.11' or game.parent.parent != ROOT / 'build/social':
            raise RuntimeError('Expected a fresh local INF competition launch')
        # Preserve the test instance's registration across restarts without opening its private files.
        (game.parent / 'client-1.21.11/inf-event').rename(game / 'inf-event')
    if quick_play:
        address = f'127.0.0.1:{cfg.port}'
        shots.write_servers_dat(address)
    shots.write_options(cfg.lang, cfg.gui_scale)
    command = [cfg.java, '-XstartOnFirstThread', '-Xms512m', '-Xmx3g', '-Djava.awt.headless=true',
               '-Djava.net.preferIPv4Stack=true', '-Duser.home=' + str(game), '-Djava.io.tmpdir=' + str(game),
               '-Dorg.lwjgl.system.SharedLibraryExtractPath=' + str(game / 'natives'), '-cp', cp,
               'net.minecraft.client.main.Main', '--username', cfg.name, '--version', shots.VERSION,
               '--gameDir', game, '--assetsDir', GAME / 'assets', '--assetIndex', index,
               '--uuid', shots.offline_uuid(cfg.name), '--accessToken', '0', '--versionType', 'release',
               '--width', width, '--height', height]
    if quick_play:
        command.extend(['--quickPlayMultiplayer', address])
    if fabric:
        from inf_fixture import prepare
        command = prepare(shots, command)
    command, token, port_file = shots.start_agent_client(cfg, command)
    settings = shots.AGENT_DIR / 'agent.properties'
    with settings.open('a') as out:
        out.write(f'listenPort={control}\n')
    with (game / 'client-console.log').open('wb') as log:
        child = subprocess.Popen(command, cwd=game, stdin=subprocess.DEVNULL, stdout=log,
                                 stderr=subprocess.STDOUT, start_new_session=False,
                                 env=dict(os.environ, ALSOFT_DRIVERS='null', HOME=str(game), TMPDIR=str(game)))
    state['child'] = child
    try:
        port = shots.wait_agent_port(port_file, child.pid)
        assert port == control and shots.listener_pid(port) == child.pid
        state['agent'] = {'port': port, 'token': token}
        return child.pid
    except BaseException:
        stop_child(child)
        raise
    finally:
        settings.unlink(missing_ok=True)


class Client:
    def __init__(self, run, version, name, nick, proxy, game):
        self.run, self.version, self.name = run, version, name
        self.label = ('Nick' if nick else '') + name
        self.proxy, self.game = proxy, game
        self.pid = None
        self.fabric = False
        self.state = {}
        shots = self.shots = load_shots()
        shots.VERSION, shots.MC_DIR = version, GAME
        shots.AGENT_DIR = run / 'glfw'
        shots.GAME_DIR = run / ('client-' + version)
        shots.OUT = run / 'shots'
        self.log = shots.GAME_DIR / 'client-console.log'
        self.profile = run / 'game/minestom-data/players' / (str(shots.offline_uuid(name)) + '.json')
        if version in sdl.VERSIONS:
            sdl.install(shots)

    def launch(self):
        shots = self.shots
        jar = GAME / 'versions' / self.version / (self.version + '.jar')
        if hashlib.sha1(jar.read_bytes()).hexdigest() != VERSIONS[self.version]:
            raise RuntimeError(f'Unexpected vanilla client build for {self.version}')
        if self.version not in sdl.VERSIONS and shots.listener_pid(getattr(shots, 'CONTROL_PORT', CONTROL)):
            raise RuntimeError('GLFW control port busy')
        self.check_owner()
        cfg = SimpleNamespace(java=str(self.run / 'local-java'), name=self.name, size='1600x900',
                              gui_scale=3, lang='zh_cn', port=PROXY, managed_group=True)
        state = self.state
        self.pid = (shots.start_client(cfg, None, state) if self.version in sdl.VERSIONS
                    else launch_glfw(shots, cfg, state, fabric=self.fabric))
        self.session = shots.Session(cfg, None, state['agent'])

    def start(self):
        self.launch()
        shots = self.shots

        def ready():
            if self.version in sdl.VERSIONS and 'DisconnectedScreen' in self.session.screen():
                # The initial splash overlay can still cover an early disconnect.
                time.sleep(3)
                self.session.shot('disconnect-' + self.version)
                raise RuntimeError(f'{self.version} disconnected before lobby, see {shots.OUT}')
            return self.loaded() and any('[+]' in line and self.label in line for line in self.messages())
        self.until(ready, 'pack and lobby presence', 65)
        time.sleep(3)
        self.verify_pack()
        self.session.key('Escape')
        self.session.clear_chat()
        verify_identity(self.cmd('cv identity', '群组身份'))
        print(f'PASS {self.version} identity default, ordinary player', flush=True)
        self.cmd('cv status', '大厅')
        print(f'PASS {self.version} {self.name} loaded {VERSIONS[self.version]}', flush=True)

    def verify_pack(self):
        downloads = self.shots.GAME_DIR / 'downloads'
        record = json.loads((downloads / 'log.json').read_text().splitlines()[-1])
        assert record['url'].startswith(f'http://127.0.0.1:{PACK}/r/')
        checksum = hashlib.sha1((ROOT / 'build/proxy/input/craftov.zip').read_bytes()).hexdigest()
        assert checksum == record['hash'] == hashlib.sha1((downloads / record['file']['name']).read_bytes()).hexdigest()
        print('PASS', self.version, 'PackBridge', record['file']['size'], checksum, flush=True)

    def check_owner(self):
        for port, pid, name in [(PROXY, self.proxy, 'proxy'), (PACK, self.proxy, 'proxy'), (26231, self.game, 'game')]:
            if self.shots.listener_pid(port) != pid or self.shots.process_cwd(pid) != self.run / name:
                raise RuntimeError(f'Lost local listener {port}')

    def loaded(self):
        reload = self.log.read_text(errors='replace').rsplit('Reloading ResourceManager:', 1)[-1]
        backend = (self.run / 'game/console.log').read_text(errors='replace')
        return ('server/00000000/' in reload and 'blocks.png-atlas' in reload
                and f'player={self.name} status=SUCCESSFULLY_LOADED' in backend)

    def messages(self):
        return [s.split('[CHAT] ', 1)[1] for s in self.log.read_text(errors='replace').splitlines() if '[CHAT] ' in s]

    def until(self, predicate, what, seconds=12):
        def check():
            if not self.shots.pid_alive(self.pid) or 'Client disconnected with reason:' in self.log.read_text(errors='replace'):
                raise RuntimeError(f'{self.version} disconnected, see {self.log}')
            return predicate()
        self.session.wait_until(check, seconds, f'{self.version} {what}')

    def expect(self, text, start=0):
        self.until(lambda: any(text in s for s in self.messages()[start:]), text)
        return next(s for s in self.messages()[start:] if text in s)

    def cmd(self, command, text):
        start = len(self.messages())
        self.session.cmd(command)
        return self.expect(text, start)

    def tab(self, stage):
        self.check_owner()
        assert self.loaded()
        self.session.down('Tab')
        try:
            time.sleep(.6)
            self.session.shot(f'{stage}-{self.version}')
        finally:
            self.session.up('Tab')

    def disconnect(self):
        self.check_owner()
        disconnect_client(self.session, self.name, self.run / 'proxy/console.log')
        self.stop()

    def stop(self):
        stop_child(self.state.get('child'))
        self.pid = None


def verify_identity(line):
    if line.strip() != '群组身份 · default · 普通玩家':
        raise RuntimeError(f'Expected default group and ordinary player, got {line!r}')


def chat(sender, recipient, label, *, command=None, private=False):
    text = 'mix' + secrets.token_hex(5)
    if command:
        sender.session.cmd(command + ' ' + text)
    else:
        sender.session.chat(text)
    for client in [sender] if private else [sender, recipient]:
        line = client.expect(text)
        assert label in line and sender.label in line, line
    time.sleep(.45)
    for client in (sender, recipient):
        assert sum(text in s for s in client.messages()) == int(not private or client is sender), client.messages()[-5:]


def client_wrapper(run, *, allow_pack, proxy_port=PROXY, pack_port=PACK, second_control=False):
    # The first-screen probe needs only the proxy. Mixed play also loads a local pack.
    allowed = f'(remote ip "localhost:{proxy_port}")'
    if allow_pack:
        allowed += f' (remote ip "localhost:{pack_port}")'
    inputs = f'(local ip "localhost:{CONTROL}")'
    if second_control:
        inputs += f' (local ip "localhost:{CONTROL + 1}")'
    policy = f'''(version 1)(allow default)(deny network-outbound (remote ip "*:*"))
(allow network-outbound {allowed})
(deny network-inbound (local ip "*:*"))(allow network-inbound {inputs})'''
    wrapper = run / 'local-java'
    with wrapper.open('x') as out:
        out.write(f'''#!/bin/sh
exec /usr/bin/sandbox-exec -p '{policy}' /usr/bin/java "$@"
''')
    wrapper.chmod(0o700)


def main():
    directory, proxy, game, mode = sys.argv[1:]
    run = Path(directory).resolve()
    if (run.parent != ROOT / 'build/social' or not run.name.startswith('run-') or sys.platform != 'darwin'
            or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file()):
        raise SystemExit('Only use the isolated social fixture on macOS')
    client_wrapper(run, allow_pack=True)
    tag = secrets.token_hex(4)
    a, b = [Client(run, v, name + tag, mode == 'nickname', int(proxy), int(game))
            for v, name in [('1.21.11', 'Old'), ('26.4', 'New')]]
    with contextlib.ExitStack() as stack:
        for client in (a, b):
            stack.callback(client.stop)
            client.start()
        a.expect('[+] [Local] ' + b.label)
        for player, other in ((a, b), (b, a)):
            chat(player, other, '[大厅]')
            chat(player, other, 'Staff', command='sc')
            player.tab('lobby')
        print('PASS simultaneous vanilla lobby, both directions and staff', flush=True)
        for client in (a, b):
            client.session.cmd('cv queue proving NORMAL')
        first, second = [re.search(r'行动 #(\d+) · proving · 小队 (\d+)', c.expect('行动 #')).groups() for c in (a, b)]
        assert first[0] == second[0] and first[1] != second[1], (first, second)
        for player, other in ((a, b), (b, a)):
            assert player.loaded() and json.loads(player.profile.read_text())['activeRaid']
            player.tab('separate')
            chat(player, other, '[小队]', private=True)
            player.cmd('sc hidden' + tag, '行动中只能使用小队聊天')
        assert not any('hidden' + tag in s for c in (a, b) for s in c.messages())
        print('PASS opposing squads', first, second, flush=True)
        for client in (a, b):
            client.cmd('cv leave confirm', '行动结算')
            time.sleep(2)
            client.session.key('Escape')
            client.cmd('cv status', '大厅')
            saved = json.loads(client.profile.read_text())
            assert not saved.get('activeRaid') and len(saved['reports']) == 1
        chat(b, a, '[大厅]')
        a.cmd('party invite ' + b.label, '已发出邀请')
        b.cmd('party accept', '已加入小队')
        marks = {c: len(c.messages()) for c in (a, b)}
        a.cmd('cv queue proving NORMAL', '已加入匹配')
        together = [re.search(r'行动 #(\d+) · proving · 小队 (\d+)', c.expect('行动 #', marks[c])).groups()
                    for c in (a, b)]
        assert together[0] == together[1] and together[0][0] != first[0], together
        time.sleep(2)
        # Party members share the same spawn. Move apart so both clients can see the allied outline.
        for viewer, mate in ((a, b), (b, a)):
            viewer.check_owner()
            viewer.session.down('s')
            try:
                time.sleep(.63)
            finally:
                viewer.session.up('s')
            time.sleep(.6)
            viewer.session.shot('friendly-' + viewer.version)
            viewer.session.down('w')
            try:
                time.sleep(.63)
            finally:
                viewer.session.up('w')
            time.sleep(.6)
        for player, other in ((a, b), (b, a)):
            player.tab('together')
            chat(player, other, '[小队]')
        print('PASS mixed-version party and private squad chat', together, flush=True)
        for client in (a, b):
            client.cmd('cv leave confirm', '行动结算')
            time.sleep(2)
            client.session.key('Escape')
            client.cmd('cv status', '大厅')
            saved = json.loads(client.profile.read_text())
            assert not saved.get('activeRaid') and len(saved['reports']) == 2
        b.disconnect()
        a.expect('[-] [Local] ' + b.label)
        for sign in ('+', '-'):
            assert sum(f'[{sign}] [Local] {b.label}' in s for s in a.messages()) == 1
        a.tab('returned')
        a.disconnect()
        print('PASS settlement, lobby restored, join and quit exactly once', flush=True)


if __name__ == '__main__':
    def terminate(*_):
        raise SystemExit(130)
    signal.signal(signal.SIGTERM, terminate)
    main()
