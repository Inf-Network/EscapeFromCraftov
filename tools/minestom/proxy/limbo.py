"""Capture the first local UniversalAuth screen without sending any player input."""
import hashlib
import json
import os
import re
import secrets
import signal
import sys
import time
import zipfile
from pathlib import Path
from types import SimpleNamespace

from mixed import CONTROL, GAME, PROXY, ROOT, client_wrapper, launch_glfw, load_shots, stop_child
import sdl


PROTOCOLS = {'1.21.11': 774, '26.1': 775, '26.1.1': 775, '26.1.2': 775, '26.2': 776, '26.3': 777, '26.4': 778}


def outcome(proxy, console, name, screen):
    """Only count this launch's two-sided evidence, never a generic disconnect or timeout."""
    routed = f'[universalauth]: Login route: username={name},' in proxy
    prompt = '[CHAT] 请输入 /register ' in console
    refused = re.search(r'\[initial connection\] /127\.0\.0\.1:\d+ has disconnected: UniversalAuth 仅支持 Minecraft ', proxy)
    if refused and not routed and not prompt and 'DisconnectedScreen' in screen:
        return 'UNSUPPORTED'
    if routed and prompt and not refused and 'DisconnectedScreen' not in screen:
        return 'REGISTRATION_PROMPT'
    return None


def main():
    directory, pid, version = sys.argv[1:]
    run = Path(directory).resolve()
    if (sys.platform != 'darwin' or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file()
            or run.parent != ROOT / 'build/social' or not run.name.startswith('run-')
            or version not in PROTOCOLS):
        raise SystemExit('Expected an isolated macOS Limbo run')
    shots = load_shots()

    def check_owner():
        if shots.listener_pid(PROXY) != int(pid) or shots.process_cwd(int(pid)) != run / 'proxy':
            raise RuntimeError('Lost the owned loopback proxy')

    check_owner()
    proxy = run / 'proxy/console.log'
    offset = proxy.stat().st_size
    folder = GAME / 'versions' / version
    manifest = json.loads((folder / f'{version}.json').read_text())
    jar = folder / f'{version}.jar'
    sha1 = hashlib.sha1(jar.read_bytes()).hexdigest()
    if manifest['id'] != version or sha1 != manifest['downloads']['client']['sha1']:
        raise RuntimeError(f'Unexpected vanilla JAR for {version}')
    with zipfile.ZipFile(jar) as src:
        protocol = json.loads(src.read('version.json'))['protocol_version']
    if protocol != PROTOCOLS[version]:
        raise RuntimeError(f'Unexpected protocol {protocol} for {version}')
    name = 'Entry' + secrets.token_hex(4)
    print('CLIENT', version, protocol, name, sha1, flush=True)
    shots.VERSION, shots.MC_DIR = version, GAME
    shots.AGENT_DIR = run / ('glfw-' + version)
    shots.GAME_DIR = run / ('client-' + version)
    shots.OUT = run / 'shots'
    wrapper = run / 'local-java'
    client_wrapper(run, allow_pack=False)
    cfg = SimpleNamespace(java=str(wrapper), name=name, size='1600x900', gui_scale=3,
                          lang='zh_cn', port=PROXY, managed_group=True)
    state = {}
    try:
        if version in sdl.VERSIONS:
            sdl.install(shots)
            shots.start_client(cfg, None, state)
        else:
            if shots.listener_pid(CONTROL):
                raise RuntimeError('GLFW control port busy')
            launch_glfw(shots, cfg, state)
        session = shots.Session(cfg, None, state['agent'])
        log = shots.GAME_DIR / 'client-console.log'
        session.wait_until(lambda: f'Connecting to 127.0.0.1, {PROXY}' in log.read_text(errors='replace'),
                           30, 'local Quick Play')

        def observe():
            if state['child'].poll() is not None:
                raise RuntimeError(f'{version} client stopped before the first screen')
            screen = session.screen() if version in sdl.VERSIONS else ''
            with proxy.open('rb') as output:
                output.seek(offset)
                current = output.read().decode(errors='replace')
            return outcome(current, log.read_text(errors='replace'), name, screen)

        # The loading overlay can cover the disconnect screen for several frames.
        deadline = time.monotonic() + 12
        while not observe() and time.monotonic() < deadline:
            time.sleep(.25)
        time.sleep(3)
        check_owner()
        session.shot('limbo-' + version)
        result = observe()
        expected = 'UNSUPPORTED' if version == '26.4' else 'REGISTRATION_PROMPT'
        if result != expected:
            raise RuntimeError(f'{version}: expected {expected}, observed {result or "INCONCLUSIVE"}, see {shots.OUT}')
        print(f'OBSERVED {version} ({protocol}) {result}', flush=True)
    finally:
        stop_child(state.get('child'))
        wrapper.unlink(missing_ok=True)


if __name__ == '__main__':
    def terminate(*_):
        raise SystemExit(130)
    signal.signal(signal.SIGTERM, terminate)
    main()
