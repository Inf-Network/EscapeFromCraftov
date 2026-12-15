"""Check the compact inventory workflow on a vanilla 1.21.11 or 26.4 client, or the current INF build."""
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
import sdl
from ui_proxy import proxy_command, sandbox

PORT, PACK, PROXY = 26916, 26917, 26986
mixed.CONTROL = 26918


def main(plain, direct, total, tall, short_stash, version, inf):
    if not __debug__:
        raise RuntimeError('Run the client regression with Python assertions enabled')
    shots = mixed.load_shots()
    if not shots.MACOS or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise RuntimeError('Use the independent macOS worktree with no server override')
    via = version in sdl.VERSIONS
    ports = (PORT, PACK, PROXY if via else mixed.CONTROL)
    for port in ports:
        if shots.listener_pid(port) is not None:
            raise RuntimeError(f'Port {port} is busy')
    shots.VERSION = version
    jar = mixed.GAME / 'versions' / version / f'{version}.jar'
    if hashlib.sha1(jar.read_bytes()).hexdigest() != mixed.VERSIONS[version]:
        raise RuntimeError(f'Expected vanilla {version}')
    run = Path(tempfile.mkdtemp(prefix='market-plain-' if plain else 'market-packed-', dir=ROOT / 'build'))
    print(run, flush=True)
    shots.MC_DIR, shots.GAME_DIR = mixed.GAME, run / 'client'
    shots.AGENT_DIR, shots.OUT = run / 'agent', run / 'shots'
    name = 'Shop' + secrets.token_hex(4)
    uid = shots.offline_uuid(name)
    profile = run / 'minestom-data' / 'players' / (uid + '.json')
    profile.parent.mkdir(parents=True)
    worn = dict(id='helmet_2', amount=1, dura=10.5)
    stock = [worn]
    if direct:
        stock = [dict(id='tape', amount=2), worn, dict(worn, dura=13.5)] + [dict(worn, dura=30) for _ in range(24)]
    profile.write_text(json.dumps(dict(uuid=uid, name=name, receivedStarter=True, tutorialDone=True,
                                       briefed=True, level=8, money=75000, stash=stock)))
    seller = shots.offline_uuid('MarketTester')
    other = profile.with_name(seller + '.json')
    other.write_text(json.dumps(dict(uuid=seller, name='MarketTester', level=8, money=10000, receivedStarter=True)))
    book = run / 'minestom-data/market.json'
    now = int(time.time() * 1000)
    offers = {}
    # More than one compact page in both the catalogue and the selected item.
    products = ['battery', 'copper_coil', 'gold_bar', 'pocket_watch', 'tape', 'screws', 'medkit_s',
                'pack_1', 'rig_2', 'toolset', 'water_tabs'] + ['helmet_2'] * 11
    for i, item in enumerate(products):
        key = secrets.token_hex(16)
        offers[key] = dict(id=key, seller=seller, sellerName='MarketTester', item=dict(id=item, amount=1),
                           price=5000 + i if item == 'helmet_2' else 9999999, created=now, expires=now + 3600000)
    book.write_text(json.dumps(dict(revision=1, listings=offers)))
    shots.OPTIONS['forceUnicodeFont'] = 'true'
    wrapper = run / 'local-java'
    address = PROXY if via else PORT
    policy = sandbox(address, PACK)
    wrapper.write_text(f"#!/bin/sh\nexec /usr/bin/sandbox-exec -p '{policy}' /usr/bin/java \"$@\"\n")
    wrapper.chmod(0o700)
    height = 960 if tall else 720
    cfg = SimpleNamespace(java=str(wrapper), name=name, size=f'1280x{height}', lang='zh_cn', port=address,
                          gui_scale=0, managed_group=True)
    log = run / 'server.log'
    launcher = ROOT / 'platform/minestom/build/install/craftov/bin/craftov'
    pack = {} if plain else dict(CRAFTOV_PACK_FILE=str(ROOT / 'build/minestom/pack/craftov.zip'),
                                 CRAFTOV_PACK_PORT=str(PACK))
    with log.open('wb') as out:
        server = subprocess.Popen([launcher], cwd=run, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT,
                                  env=dict(PATH=os.environ['PATH'], HOME=str(run), TMPDIR=str(run), LANG='en_US.UTF-8',
                                           JAVA_OPTS='-Djava.awt.headless=true', CRAFTOV_PORT=str(PORT), CRAFTOV_AUTH='local',
                                           CRAFTOV_CONTENT=str(ROOT / 'build/world-content'), **pack))
    state = {}
    gateway = None
    try:
        for _ in range(300):
            if server.poll() is not None:
                raise RuntimeError(f'Server exited, see {log}')
            if f'127.0.0.1:{PORT} maps=' in log.read_text(errors='replace'):
                break
            time.sleep(.1)
        if shots.listener_pid(PORT) != server.pid or shots.process_cwd(server.pid) != run:
            raise RuntimeError('Unexpected listener')
        if not plain and shots.listener_pid(PACK) != server.pid:
            raise RuntimeError('Unexpected resource pack listener')
        if via:
            folder = run / 'proxy'
            command = proxy_command(folder, ROOT / 'build/proxy/input', PORT, PROXY)
            gateway_log = folder / 'gateway.log'
            with gateway_log.open('xb') as output:
                gateway = subprocess.Popen(['/usr/bin/sandbox-exec', '-p', sandbox(PORT), '/usr/bin/java',
                    '-Djava.awt.headless=true', '-Djava.net.preferIPv4Stack=true', *command], cwd=folder,
                    env=dict(PATH=os.environ['PATH'], HOME=str(folder), TMPDIR=str(folder), LANG='en_US.UTF-8'),
                    stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
            deadline = time.monotonic() + 45
            while 'Done (' not in gateway_log.read_text(errors='replace'):
                if gateway.poll() is not None or time.monotonic() > deadline:
                    raise RuntimeError(f'Proxy failed, see {gateway_log}')
                time.sleep(.2)
            if shots.listener_pid(PROXY) != gateway.pid or shots.process_cwd(gateway.pid) != folder:
                raise RuntimeError('Unexpected proxy listener')
            sdl.install(shots)
            shots.start_client(cfg, None, state)
        else:
            mixed.launch_glfw(shots, cfg, state, fabric=inf)
        session = shots.Session(cfg, None, state['agent'])
        client_log = shots.GAME_DIR / 'client-console.log'
        session.wait_until(lambda: '独立测试档案' in client_log.read_text(errors='replace'), 60, 'offline lobby')
        if not plain:
            session.wait_until(lambda: 'status=SUCCESSFULLY_LOADED' in log.read_text(), 60, 'pack accepted')
        time.sleep(11)  # Let the first-join chat warning clear the header.
        session.clear_chat()
        if inf:
            from inf_fixture import verify_trace
            verify_trace(client_log.read_text(errors='replace'), 'LOBBY')

        def aim(slot, rows=3):
            top = (6 if rows == 3 else -21) + (height - 720) // 8
            session.mouse_to((88 + slot % 9 * 18) * 4, (top + 26 + slot // 9 * 18) * 4)
            time.sleep(.22)

        def click(slot, rows=3):
            aim(slot, rows)
            session.xdo('click', '1')
            time.sleep(.5)

        def expect(title):
            if via:
                session.wait_until(lambda: title in session.screen(), 5, title)

        def capture(tag, hover=None, rows=3, title=None):
            if title:
                expect(title)
            if hover is None:
                session.park_mouse()
            else:
                aim(hover, rows)
            time.sleep(.3)
            path = session.shot(tag)
            with Image.open(path) as image:
                assert image.size == (1280, height)
                # First and last pixels of the central column of the shulker frame.
                if tag in ('compact', 'short-stash', 'short-price', 'short-back', 'short-hotkey'):
                    rgb = image.convert('RGB')
                    edges = [y for y in range(720) if rgb.getpixel((640, y)) == (0, 0, 0)]
                    print('frame edges', edges[:5], edges[-5:], flush=True)
                    assert edges[:4] == [24, 25, 26, 27] and edges[-4:] == [684, 685, 686, 687]
                    assert (edges[-1] - edges[0] + 1) // 4 == 166

        if short_stash:
            if inf:
                session.key('m')
            else:
                session.cmd('cv menu compact')
            time.sleep(.8)
            capture('compact-terminal', title='战术终端 · 三行')
            click(0)
            capture('compact-deploy', title='部署行动')
            click(18)
            capture('compact-return', title='战术终端 · 三行')
            click(1)
            capture('short-stash', title='仓库 · 全部 1/3')
            if inf:
                session.key('Escape')
                time.sleep(.5)
                session.key('b')
                time.sleep(.8)
                capture('short-hotkey')
            capture('short-value', 22)
            click(17)
            capture('short-categories', 3, title='仓库分类 · 全部')
            click(3)
            click(19)
            click(26)
            click(26)
            capture('short-source', 1, title='仓库 · 防具 3/3')
            session.key('f')
            time.sleep(.6)
            capture('short-price', 8, title='整组定价')
            click(15)
            capture('short-back', 1, title='仓库 · 防具 3/3')
            assert json.loads(profile.read_text())['money'] == 75000
            session.key('f')
            time.sleep(.6)
            expect('整组定价')
            click(8)
            session.wait_until(lambda: json.loads(profile.read_text())['money'] == 74948, 5, 'one fee')
            capture('short-listed', 22, title='仓库 · 防具 3/3')
            result = json.loads(profile.read_text())
            assert result['stash'] == stock[:1] + stock[2:]
            sale, = [l for l in json.loads(book.read_text())['listings'].values() if l['seller'] == uid]
            assert sale['item'] == worn and sale['price'] == 2614
            aim(0)
            session.xdo('click', '3')
            session.wait_until(lambda: json.loads(profile.read_text())['loadout'].get('39') == stock[2], 5, 'wear from page three')
            time.sleep(.4)
            capture('short-worn', 6, title='仓库 · 防具 2/2')
            click(6)
            session.wait_until(lambda: '39' not in json.loads(profile.read_text())['loadout'], 5, 'return worn item')
            capture('short-switch', 8)
            click(8)
            capture('short-standard', 25, 6, '仓库 26/')
            assert json.loads(profile.read_text())['stash'] == stock[:1] + stock[3:] + [stock[2]]
        elif direct:
            if inf:
                session.key('m')
                time.sleep(.8)
                capture('standard-terminal')
                session.key('Escape')
                time.sleep(.5)
                session.key('b')
            else:
                session.cmd('cv stash')
            time.sleep(1)
            if total:
                capture('stash-all', 49, 6)
            click(3, 6)   # Armour category
            click(46, 6)  # Sort by value
            click(53, 6)
            if total:
                capture('stash-filtered', 49, 6)
            capture('stash-source', 10, 6)
            session.key('f')
            time.sleep(.6)
            capture('stash-price', 26, 6)
            click(43, 6)
            capture('stash-compact', 8)
            click(15)
            capture('stash-return', 10, 6)
            assert json.loads(profile.read_text())['money'] == 75000
            session.key('f')
            time.sleep(.6)
            click(8)
            capture('stash-listed', 9, 6)
            if total:
                capture('stash-after-listing', 49, 6)
            result = json.loads(profile.read_text())
            assert result['money'] == 74948 and result['stash'] == stock[:1] + stock[2:]
            sale, = [l for l in json.loads(book.read_text())['listings'].values() if l['seller'] == uid]
            assert sale['item'] == worn and sale['price'] == 2614
        else:
            session.cmd('cv market')
            time.sleep(1)
            capture('standard', 43, 6)
            click(43, 6)
            capture('compact')
            capture('switch', 16)
            click(17)
            capture('second')
            click(22)
            click(0)
            capture('offers', 0)
            click(17)
            capture('offer-next', 0)
            click(0)
            session.wait_until(lambda: json.loads(profile.read_text())['money'] == 69980, 5, 'page two purchase')
            assert json.loads(other.read_text())['money'] == 14769
            click(13)
            capture('stash', 0)
            click(0)
            click(7)
            capture('price', 8)
            click(8)
            session.wait_until(lambda: json.loads(profile.read_text())['money'] == 69922, 5, 'one fee')
            capture('mine', 0)
            click(0)
            session.wait_until(lambda: json.loads(profile.read_text())['mailbox'] == [worn], 5, 'one return')
            capture('cancelled')
            click(15)
            click(16)
            capture('standard-return', 43, 6)
            assert len(json.loads(book.read_text())['listings']) == len(offers) - 1
    finally:
        def stop(process, command):
            if process is None or process.poll() is not None:
                return
            try:
                process.communicate(command, timeout=25)
            except (BrokenPipeError, subprocess.TimeoutExpired):
                pass
            finally:
                mixed.stop_child(process)

        # A second interrupt must not strand the two JVMs if client teardown fails.
        previous = signal.pthread_sigmask(signal.SIG_BLOCK, {signal.SIGINT, signal.SIGTERM})
        try:
            with ExitStack() as cleanup:
                cleanup.callback(stop, server, b'stop\n')
                cleanup.callback(stop, gateway, b'shutdown\n')
                cleanup.callback(mixed.stop_child, state.get('child'))
        finally:
            signal.pthread_sigmask(signal.SIG_SETMASK, previous)
    assert not any(shots.listener_pid(port) for port in ports), 'Listener still running'
    assert server.returncode == 0
    assert gateway is None or gateway.returncode == 0
    assert log.read_text().count('status=SUCCESSFULLY_LOADED') == int(not plain)
    print('PASS INF menu sizing' if inf else 'PASS vanilla compact market', 'plain' if plain else 'packed', shots.OUT)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    parser = argparse.ArgumentParser()
    parser.add_argument('--inf', action='store_true', help='Use INF shortcuts with automatic menu sizing')
    parser.add_argument('--plain', action='store_true')
    parser.add_argument('--version', choices=('1.21.11', '26.4'), default='1.21.11')
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument('--stash', action='store_true')
    modes.add_argument('--stash-total', action='store_true')
    modes.add_argument('--short-stash', action='store_true')
    parser.add_argument('--tall', action='store_true')
    args = parser.parse_args()
    if args.version == '26.4' and not args.short_stash:
        parser.error('26.4 needs --short-stash')
    if args.stash:
        PORT, PACK, mixed.CONTROL = 26939, 26940, 26941
    if args.tall and not args.stash_total:
        parser.error('--tall needs --stash-total')
    if args.stash_total:
        PORT, PACK, mixed.CONTROL = 26955, 26956, 26957
    if args.short_stash:
        PORT, PACK, mixed.CONTROL = 26981, 26982, 26983
    if args.inf:
        if args.version != '1.21.11' or not (args.short_stash or args.tall):
            parser.error('--inf needs 1.21.11 with --short-stash or --stash-total --tall')
        PORT, PACK, mixed.CONTROL = 27041, 27042, 27043
    main(args.plain, args.stash or args.stash_total or args.short_stash, args.stash_total, args.tall, args.short_stash, args.version, args.inf)
