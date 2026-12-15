"""Exercise normal registration and sign-in using disposable players in the owned local stack."""
import contextlib
import original_route
import json
import os
import re
import secrets
import signal
import sys
import time
from pathlib import Path

from mixed import Client, ROOT, VERSIONS, client_wrapper, verify_identity


def snapshot(folder, names):
    profiles = {}
    for file in folder.glob('*.json'):
        profile = json.loads(file.read_text(encoding='utf-8'))
        name = profile['name']
        if name in profiles or profile['uuid'] != file.stem:
            raise RuntimeError('Duplicated player or wrong profile key')
        profiles[name] = profile
    if profiles.keys() != set(names):
        raise RuntimeError('Unexpected set of players in the isolated backend')
    return profiles


def check_raid(profile, account, raid):
    if (not raid or profile['uuid'] != account or profile.get('activeRaid') != raid
            or (profile.get('deployment') or {}).get('raid') != raid or profile.get('reports')):
        raise RuntimeError('Player did not retain the original deployment and profile')


def check_extraction(profile, account):
    reports = profile.get('reports') or []
    stats = profile.get('stats') or {}
    if (profile['uuid'] != account or profile.get('activeRaid') or profile.get('deployment')
            or len(reports) != 1 or reports[0]['outcome'] != '撤离成功 · 常驻撤离点' or reports[0]['map'] != '试验场'
            or stats.get('raids') != 1 or stats.get('extracts') != 1):
        raise RuntimeError('Expected one successful solo Proving Ground report')


def check_settlement(profile, account):
    reports = profile.get('reports') or []
    if (profile['uuid'] != account or profile.get('activeRaid') or profile.get('deployment')
            or len(reports) != 1 or '放弃' not in reports[0]['outcome'] or reports[0]['map'] != '试验场'):
        raise RuntimeError('Expected a single settled Proving Ground raid')


def sign_in(client, password, returning):
    # Each launch has a fresh game directory. No chat history or downloaded pack can carry over.
    proxy = client.run / 'proxy/console.log'
    game = client.run / 'game/console.log'
    prefix = proxy.stat().st_size
    start = game.stat().st_size
    client.launch()
    action = 'login' if returning else 'register'
    client.until(lambda: any(f'请输入 /{action} ' in msg for msg in client.messages()), 'account prompt', 40)
    time.sleep(2)
    client.check_owner()
    if getattr(client.shots, 'CHECK_EARLY_REGISTRATION', False):
        client.cmd('inf register', '尚未确认报名账号')
        if (client.shots.GAME_DIR / 'inf-event').exists():
            raise RuntimeError('Registration before entering the backend was not blocked')
        print('PASS no device enrollment during account authentication', flush=True)
    before = proxy.read_bytes()[prefix:].decode(errors='replace')
    if f'Login route: username={client.name},' not in before or '[server connection]' in before:
        raise RuntimeError('Expected a fresh account prompt with no backend transfer')
    if game.stat().st_size != start and f'player={client.name} ' in game.read_bytes()[start:].decode(errors='replace'):
        raise RuntimeError('Backend already saw the player before authentication')
    try:
        client.session.cmd(f'login {password}' if returning else f'register {password} {password}')
    except Exception:
        # Neither driver may expose input in an exception or a chained traceback.
        raise RuntimeError(f'Failed to submit {action} on the owned client') from None
    return prefix, start


def check_identity(client, bridge, stage):
    identity = client.cmd('cv identity', '群组身份')
    if bridge:
        verify_identity(identity)
    elif identity.strip() != '尚未收到群组身份，使用普通玩家权限。':
        raise RuntimeError('Expected ordinary permissions without an identity bridge')
    print('PASS', stage, 'signed default group' if bridge else 'unbridged ordinary permissions', flush=True)


def connect(client, password, returning=False, *, competition=False, resume=False, bridge=True):
    prefix, start = sign_in(client, password, returning)
    game = client.run / 'game/console.log'
    proxy = client.run / 'proxy/console.log'
    action = 'login' if returning else 'register'
    client.until(lambda: client.loaded() and f'player={client.name} status=SUCCESSFULLY_LOADED' in
                 game.read_bytes()[start:].decode(errors='replace'), 'authenticated pack load', 70)
    after = proxy.read_bytes()[prefix:].decode(errors='replace')
    connected = f'[server connection] {client.name} -> craftov-test has connected'
    if after.count(connected) != 1 or not any('认证成功' in line for line in client.messages()):
        raise RuntimeError('Missing authentication confirmation or unique backend transfer')
    time.sleep(3)
    client.verify_pack()
    client.check_owner()
    if not returning or competition and not resume:
        client.session.key('Escape')
        time.sleep(.5)
        client.session.clear_chat()
        check_identity(client, bridge, 'lobby')
        client.cmd('cv status', '大厅')
    if competition:
        from enroll import check_admission
        check_admission(client.log.read_text(errors='replace'), resume=resume)
    elif client.fabric:
        from inf_fixture import verify
        verify(client, 'RAID' if returning else 'LOBBY')
    print(f'PASS {client.version} {action} and backend transfer', flush=True)


def step_aside(client):
    # The squad spawns together. Keep a stationary teammate out of the next screenshot.
    client.check_owner()
    client.session.down('s')
    try:
        time.sleep(.55)
    finally:
        client.session.up('s')
    time.sleep(.5)


def main():
    directory, proxy, game, *solo = sys.argv[1:]
    control = re.fullmatch(r'--current=(vanilla|inf)(-bridge)?', solo[0]) if len(solo) == 1 else None
    bridge = control is None or bool(control[2])
    if control:
        solo = ['--extract', '1.21.11']
    extract = solo[:1] == ['--extract']
    if extract:
        solo = solo[1:]
        if len(solo) != 1 or solo[0] not in VERSIONS:
            raise SystemExit('Extraction needs one cached vanilla version')
    imported = solo == ['--inf-import-play']
    enhanced = imported or solo == ['--inf-play']
    if enhanced:
        solo = []
    elif control:
        enhanced = control[1] == 'inf'
    if solo and (len(solo) != 1 or solo[0] not in VERSIONS):
        raise SystemExit('Expected a single cached vanilla version')
    run = Path(directory).resolve()
    if (sys.platform != 'darwin' or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file()
            or run.parent != ROOT / 'build/social' or not run.name.startswith('run-')
            or not (run / 'pg-data/postmaster.pid').is_file()):
        raise SystemExit('Expected the isolated social fixture and temporary database')
    client_wrapper(run, allow_pack=True)
    with contextlib.ExitStack() as stack:
        def player(version, name):
            client = Client(run, version, name, False, int(proxy), int(game))
            client.fabric = enhanced and version == '1.21.11'
            client.shots.INF_IMPORT = imported and client.fabric
            client.shots.INF_DIGEST = None
            stack.callback(client.stop)
            return client

        clients = []
        for version in solo or ('1.21.11', '26.4'):
            current = player(version, 'Play' + secrets.token_hex(4))
            password = 'Px' + secrets.token_hex(12)
            connect(current, password, bridge=bridge)
            clients.append((current, password))
            current.session.shot('lobby-' + version)
            if not solo and len(clients) == 1:
                step_aside(current)
        party = [entry[0] for entry in clients]
        a = party[0]
        if not solo:
            b = party[1]
            a.cmd('party invite ' + b.name, '已发出邀请')
            b.cmd('party accept', '已加入小队')
        a.cmd('cv queue proving NORMAL', '已加入匹配')
        entries = [re.search(r'行动 #\d+ · proving · 小队 \d+', c.expect('行动 #')).group() for c in party]
        if len(set(entries)) != 1:
            raise RuntimeError('Players did not land together')
        time.sleep(3)
        folder = run / 'game/minestom-data/players'
        original = snapshot(folder, [c.name for c in party])
        raid = original[a.name]['activeRaid']
        for profile in original.values():
            check_raid(profile, profile['uuid'], raid)
        if extract:
            start = original_route.latest(a)
            if start not in [(13.5 + 30 * i, 95.5) for i in range(4)]:
                raise RuntimeError('Unexpected starting position')
            print('PASS original solo start', start, flush=True)
        if not solo:
            step_aside(b)
        print('PASS solo deployment' if solo else 'PASS shared raid and squad', entries[0], flush=True)
        if enhanced:
            from inf_fixture import verify
            verify(a, 'RAID')
            a.session.clear_chat()
            a.session.shot('inf-squad')
        for current, password in clients:
            current.disconnect()
            if extract:
                reconnect_offset = (run / 'game/console.log').stat().st_size
            again = player(current.version, current.name)
            if current.shots.INF_IMPORT:
                if not current.shots.INF_DIGEST:
                    raise RuntimeError('Missing first INF import receipt')
                again.shots.INF_DIGEST = current.shots.INF_DIGEST
            again.shots.GAME_DIR = run / ('rejoin-' + current.version)
            again.log = again.shots.GAME_DIR / 'client-console.log'
            connect(again, password, returning=True, bridge=bridge)
            again.expect(entries[0])
            if control:
                check_identity(again, bridge, 'rejoin')
            check_raid(snapshot(folder, original)[again.name], original[again.name]['uuid'], raid)
            again.session.shot('rejoin-' + again.version)
            if extract:
                if original_route.latest(again, reconnect_offset) != start:
                    raise RuntimeError('Reconnect did not restore the solo position')
                original_route.walk(again)
                again.session.shot('permanent-exit-' + again.version)
                again.expect('撤离成功')
                again.expect('行动结算')
            else:
                again.cmd('cv leave confirm', '行动结算')
            time.sleep(2)
            again.session.shot('settlement-' + again.version)
            again.session.key('Escape')
            time.sleep(.5)
            again.cmd('cv status', '大厅')
            if again.fabric:
                verify(again, 'LOBBY')
            again.disconnect()
        for name, profile in snapshot(folder, original).items():
            if extract:
                check_extraction(profile, original[name]['uuid'])
                print('PASS', solo[0], 'walked into permanent exit, one successful report and one extraction', flush=True)
            else:
                check_settlement(profile, original[name]['uuid'])
        if solo:
            print('PASS', solo[0], 'solo rejoin and single settlement', flush=True)
        else:
            print('PASS two players restored their original squad and settled once each', flush=True)


if __name__ == '__main__':
    def terminate(*_):
        raise SystemExit(130)
    signal.signal(signal.SIGTERM, terminate)
    main()
