"""Exercise opt-in competition registration using a single disposable account."""
import os
import re
import secrets
import signal
import sys
import time
from pathlib import Path

from auth_play import connect, sign_in, snapshot
from mixed import Client, ROOT, client_wrapper


def check_admission(log, *, resume=False):
    records = re.findall(r'^\d{2}:\d{2}:\d{2}\.\d{3} \[Render thread/(INFO|DEBUG)\] (.*)$', log, re.M)
    marks = (('DEBUG', 'Sent craftov:proof (64 bytes)'), ('INFO', '[System] [CHAT] 比赛设备验证通过。'),
             ('DEBUG', 'Replied to craftov:hello 1'), ('DEBUG', 'Received craftov:state 2 -> RAID' if resume else 'Received craftov:state 0 -> LOBBY'))
    if any(records.count(mark) != 1 for mark in marks):
        raise RuntimeError('Expected a single admission before the lobby handshake')
    positions = [records.index(mark) for mark in marks]
    if positions != sorted(positions):
        raise RuntimeError('Unexpected order of competition admission')


def main():
    directory, proxy, game = sys.argv[1:]
    run = Path(directory).resolve()
    if (sys.platform != 'darwin' or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file()
            or run.parent != ROOT / 'build/social' or not run.name.startswith('run-')
            or not (run / 'pg-data/postmaster.pid').is_file()):
        raise SystemExit('Expected the isolated social fixture and temporary database')
    os.umask(0o077)
    client_wrapper(run, allow_pack=True)
    name = 'Event' + secrets.token_hex(4)
    current = Client(run, '1.21.11', name, False, int(proxy), int(game))
    current.fabric = True
    current.shots.CHECK_EARLY_REGISTRATION = True
    clients = [current]
    password = 'Px' + secrets.token_hex(12)
    try:
        connect(current, password)
        current.check_owner()
        current.cmd('inf key', '本机尚未登记')
        if (current.shots.GAME_DIR / 'inf-event').exists():
            raise RuntimeError('A read-only status command enrolled this fresh client')
        folder = run / 'game/minestom-data/players'
        player = snapshot(folder, [name])[name]['uuid']
        current.cmd('inf register', '本机已登记 127.0.0.1:26230')
        time.sleep(.5)
        rows = [m for m in current.messages() if re.fullmatch(r'[a-f0-9-]{36} [A-Za-z0-9+/=]+', m)]
        if len(rows) != 1:
            raise RuntimeError('Expected a single public registration row')
        if rows[0].split()[0] != player:
            raise RuntimeError('Registration ID and authenticated game profile differ')
        print('PASS opt-in registration matches the authenticated profile', flush=True)
        current.cmd('inf key', '本机已登记')
        current.until(lambda: current.messages().count(rows[0]) == 2, 'unchanged public entry')
        current.disconnect()
        roster = run / 'game/enrolled.txt'
        pending = roster.with_suffix('.tmp')
        with pending.open('x') as out:
            out.write(rows[0] + '\n')
        pending.rename(roster)
        ready = run / 'game/ready'
        deadline = time.monotonic() + 75
        while not ready.exists():
            if time.monotonic() > deadline:
                raise RuntimeError('No local competition backend')
            time.sleep(.1)
        game = int(ready.read_text())
        match = run / 'game/competition/minestom-data/players'
        original = (folder / (player + '.json')).read_bytes()
        if list(match.glob('*.json')):
            raise RuntimeError('Expected a fresh competition directory')
        entrant = Client(run, '1.21.11', name, False, int(proxy), game)
        clients.append(entrant)
        entrant.fabric = True
        entrant.shots.RESTORE_TEST_REGISTRATION = True
        entrant.shots.GAME_DIR = run / 'rejoin-1.21.11'
        entrant.log = entrant.shots.GAME_DIR / 'client-console.log'
        connect(entrant, password, returning=True, competition=True)
        if snapshot(match, [name])[name]['uuid'] != player:
            raise RuntimeError('Unexpected competition profile')
        entrant.session.clear_chat()
        entrant.session.shot('competition-lobby')
        entrant.disconnect()
        print('PASS same account with the registered INF client reached the competition lobby', flush=True)
        entry = match / (player + '.json')
        settled = entry.read_bytes()
        # Reuse no registration for either negative control. Both sign in normally.
        for version in ('1.21.11', '26.4'):
            guest = Client(run, version, name, False, int(proxy), game)
            if version == '1.21.11':
                guest.fabric = True
                guest.shots.GAME_DIR = run / 'guest-1.21.11'
                guest.log = guest.shots.GAME_DIR / 'client-console.log'
            clients.append(guest)
            sign_in(guest, password, True)
            guest.session.wait_until(lambda: '验证超时' in guest.log.read_text(errors='replace') or
                                     (not guest.fabric and '验证超时' in guest.session.screen()),
                                     35, 'unregistered client admission timeout')
            if (not any('认证成功' in m for m in guest.messages()) or
                    any('比赛设备验证通过' in m or '独立测试档案' in m for m in guest.messages()) or
                    'Sent craftov:proof' in guest.log.read_text(errors='replace') or
                    (guest.shots.GAME_DIR / 'inf-event').exists()):
                raise RuntimeError('Unexpected enrollment or admission on an unregistered session')
            guest.stop()
            if entry.read_bytes() != settled or (folder / (player + '.json')).read_bytes() != original:
                raise RuntimeError('Unexpected profile change during competition checks')
            print('PASS', version, 'unregistered client refused after sign-in, profiles unchanged', flush=True)
        print('PASS ordinary and competition profiles remain separate', flush=True)
    finally:
        for client in reversed(clients):
            client.stop()


if __name__ == '__main__':
    def terminate(*_):
        raise SystemExit(130)
    signal.signal(signal.SIGTERM, terminate)
    main()
