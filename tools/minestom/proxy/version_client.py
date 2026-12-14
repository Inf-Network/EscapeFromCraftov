"""Exercise one cached vanilla client on the loopback proxy owned by run.js."""
import hashlib
import json
import os
import re
import signal
import sys
import time
import zipfile
from pathlib import Path
from types import SimpleNamespace

import sdl
from mixed import CONTROL, GAME, ROOT, client_wrapper, disconnect_client, launch_glfw, load_shots, stop_child

PROXY, PACK = 26170, 26174
PROTOCOLS = {'1.21.11': 774, '26.1': 775, '26.1.1': 775, '26.1.2': 775, '26.2': 776, '26.3': 777, '26.4': 778}


def main():
    shots = load_shots()
    version, name, directory, proxy_pid, *options = sys.argv[1:]
    run = Path(directory).resolve()
    if (not shots.MACOS or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file()
            or run.parent != ROOT / 'build/proxy' or not run.name.startswith('run-')
            or version not in PROTOCOLS or options not in ([], ['--hangar'])):
        raise SystemExit('Use the isolated macOS proxy harness')

    def check_proxy():
        for port in (PROXY, PACK):
            if shots.listener_pid(port) != int(proxy_pid) or shots.process_cwd(int(proxy_pid)) != run / 'proxy':
                raise RuntimeError('Lost local proxy listener ' + str(port))

    def terminate(*_):
        raise SystemExit(130)

    signal.signal(signal.SIGTERM, terminate)
    check_proxy()
    folder = GAME / 'versions' / version
    metadata = json.loads((folder / f'{version}.json').read_text())
    jar = folder / f'{version}.jar'
    if metadata['id'] != version or hashlib.sha1(jar.read_bytes()).hexdigest() != metadata['downloads']['client']['sha1']:
        raise RuntimeError('Unexpected vanilla JAR for ' + version)
    with zipfile.ZipFile(jar) as source:
        protocol = json.loads(source.read('version.json'))['protocol_version']
        if protocol != PROTOCOLS[version]:
            raise RuntimeError(f'{version}: unexpected protocol {protocol}')
    print(f'CLIENT {version} protocol {protocol}', flush=True)
    shots.VERSION, shots.MC_DIR = version, GAME
    shots.AGENT_DIR = run / ('glfw-' + version)
    shots.OUT = run / 'shots'
    wrapper = run / 'local-java'
    cfg = SimpleNamespace(port=PROXY, java=str(wrapper), size='1600x900', lang='zh_cn', gui_scale=3,
                          name=name, managed_group=True)
    if version in sdl.VERSIONS:
        sdl.install(shots)
    account = run / 'game/minestom-data/players' / (str(shots.offline_uuid(name)) + '.json')
    expected = hashlib.sha1((ROOT / 'build/proxy/input/craftov.zip').read_bytes()).hexdigest()
    state = {}

    def read_log():
        return (shots.GAME_DIR / 'client-console.log').read_text(errors='replace')

    def connected():
        data = read_log()
        if state['child'].poll() is not None or any(text in data for text in (
                'Client disconnected with reason:', 'Disconnected from server', 'Failed to load server resource pack')):
            raise RuntimeError(f'{version} disconnected or pack failed, see {shots.GAME_DIR}')
        return data

    def loaded():
        reload = connected().rsplit('Reloading ResourceManager:', 1)[-1]
        return 'server/00000000/' in reload and 'blocks.png-atlas' in reload

    def launch(suffix=''):
        check_proxy()
        shots.GAME_DIR = run / ('client-' + version + suffix)
        if version in sdl.VERSIONS:
            shots.start_client(cfg, None, state)
        else:
            if shots.listener_pid(CONTROL):
                raise RuntimeError('GLFW control port busy')
            launch_glfw(shots, cfg, state)
        session = shots.Session(cfg, None, state['agent'])
        session.wait_until(loaded, 65, 'complete server pack reload')
        downloads = shots.GAME_DIR / 'downloads'
        record = json.loads((downloads / 'log.json').read_text().splitlines()[-1])
        if not (record['url'].startswith(f'http://127.0.0.1:{PACK}/r/')
                and expected == record['hash'] == hashlib.sha1((downloads / record['file']['name']).read_bytes()).hexdigest()):
            raise RuntimeError('Unexpected resource pack')
        time.sleep(4)
        return session

    def capture(view, title=None):
        check_proxy()
        if not loaded():
            raise RuntimeError('Resource pack rolled back')
        if version in sdl.VERSIONS:
            session.wait_until(lambda: (title in session.screen() if title else session.screen() == 'none'),
                               8, title or 'unobstructed view')
        if title:
            session.park_mouse()
        time.sleep(.6)
        session.shot(f'{view}-{version}')

    def click(x, y):
        session.mouse_to(x, y)
        time.sleep(.25)
        session.xdo('click', '1')
        time.sleep(.6)

    def expect(text, offset=0, timeout=12):
        session.wait_until(lambda: text in connected()[offset:], timeout, text)

    def disconnect():
        check_proxy()
        disconnect_client(session, name, run / 'proxy/velocity.log')
        stop_child(state['child'])
        state.clear()

    client_wrapper(run, allow_pack=True, proxy_port=PROXY, pack_port=PACK)
    try:
        session = launch()
        session.key('Escape')
        time.sleep(.5)
        session.clear_chat()
        session.cmd('cv status')
        expect('[CHAT] 大厅')
        session.clear_chat()
        capture('lobby')
        session.cmd('cv')
        capture('terminal', '战术终端')
        # Compact 1600x900, GUI scale 3. Use the real tiles, including on the exported
        # maps where the initial selection is Rustport rather than Proving Ground.
        click(500, 220)
        capture('maps', '部署行动')
        if options:
            click(1090, 265)
        capture('deploy', '部署行动')
        click(1050, 571)
        expect('已加入匹配 proving', timeout=8)
        expect('行动 #', timeout=25)
        time.sleep(6)
        session.clear_chat()
        capture('raid')
        session.cmd('cv')
        capture('raid-menu', '行动终端')
        session.key('Escape')
        time.sleep(.6)
        if version == '26.2':
            location = re.search(r'行动 #\d+ · proving · 小队 \d+', connected()).group()
            disconnect()
            session = launch('-rejoin')
            expect(location)
            session.clear_chat()
            capture('rejoin')
        start = len(connected())
        session.cmd('cv leave confirm')
        expect('行动结算', start)
        time.sleep(1)
        capture('settlement', '行动结算')
        session.key('Escape')
        time.sleep(.6)
        start = len(connected())
        session.cmd('cv status')
        expect('[CHAT] 大厅', start)
        session.clear_chat()
        capture('returned')
        profile = json.loads(account.read_text(encoding='utf-8'))
        if (profile.get('activeRaid') or profile.get('deployment') or len(profile['reports']) != 1
                or '放弃' not in profile['reports'][0]['outcome']):
            raise RuntimeError('Expected exactly one settled raid')
        disconnect()
    finally:
        signal.signal(signal.SIGTERM, signal.SIG_IGN)
        signal.signal(signal.SIGINT, signal.SIG_IGN)
        stop_child(state.get('child'))
        wrapper.unlink(missing_ok=True)


if __name__ == '__main__':
    main()
