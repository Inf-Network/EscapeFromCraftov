"""Two local Fabric clients, normal enrollment, authenticated play, extraction and restart."""
import contextlib
import json
import os
import re
import secrets
import shutil
import signal
import sys
import time
from pathlib import Path
from uuid import UUID

from auth_play import check_raid, connect, snapshot
import original_route
from mixed import CONTROL, ROOT, Client, client_wrapper


def prepare_content(game):
    # Only change the spawns and fixture population. Walk into the original six-second exit.
    source = ROOT / 'build/world-content/templates'
    content = game / 'event-content'
    (content / 'maps').mkdir(parents=True)
    for name in ('craftov_lobby', 'craftov_tpl_proving'):
        shutil.copytree(source / name, content / 'templates' / name)
    data = {'id': 'proving', 'name': '试验场', 'template': 'craftov_tpl_proving', 'raid-minutes': 15,
            'time': 'day', 'test': True, 'enabled': True,
            'spawns': [dict(x=x, y=65, z=14.5, yaw=180, group=1) for x in (106.5, 107.5)],
            'extracts': [dict(id='t_always', name='常驻撤离点', x=106.5, y=65, z=8.5, radius=2.5,
                              type='ALWAYS', seconds=6)]}
    (content / 'maps/proving.yml').write_text(json.dumps(data, ensure_ascii=False))


def switch(game, rows=None):
    request = game / ('restart' if rows is None else 'enrolled.txt')
    ready = game / ('restarted' if rows is None else 'ready')
    with (game / 'transition.tmp').open('x') as f:
        if rows:
            f.write('\n'.join(rows) + '\n')
    (game / 'transition.tmp').rename(request)
    deadline = time.monotonic() + 80
    while not ready.exists():
        if time.monotonic() > deadline:
            raise RuntimeError('Owned tournament backend did not start')
        time.sleep(.1)
    return int(ready.read_text())


def task_income(baseline, profile):
    # A new account may roll the one-extraction objective. In this fixture no
    # other objective can advance. Derive its payout from the pre-raid tasks.
    if baseline.get('taskDay') != profile.get('taskDay'):
        raise RuntimeError('Daily reset crossed the measurement window')
    tasks = baseline['tasks']
    if len(tasks) != 3 or len({t['kind'] for t in tasks}) != 3:
        raise RuntimeError('Unexpected initial daily objectives')
    expected, income = [], 0
    for task in tasks:
        if task.get('done') or task.get('progress', 0):
            raise RuntimeError('Expected fresh objectives')
        if task['kind'] == 'EXTRACT':
            task = dict(task, progress=1)
            if task['target'] == 1:
                if task['reward'] != 7000:
                    raise RuntimeError('Unexpected first-extraction award')
                task['done'] = True
                income = 7000
        expected.append(task)
    if profile['tasks'] != expected or profile['stats'].get('tasks_done', 0) != int(bool(income)):
        raise RuntimeError('Unexpected task credit during competition')
    return income


def check_results(profile, baseline, account):
    reports = profile.get('reports', [])
    if (profile['uuid'] != account or profile.get('activeRaid') or profile.get('deployment') or len(reports) != 1
            or reports[0]['map'] != '试验场' or '撤离成功' not in reports[0]['outcome']
            or profile['stats'].get('raids') != 1 or profile['stats'].get('extracts') != 1):
        raise RuntimeError('Expected one successful tournament extraction')
    income = task_income(baseline, profile)
    if profile['money'] != baseline['money'] - 1000 + income:
        raise RuntimeError('Tournament balance did not reconcile with the fee and earned task award')
    print('PASS entry fee 1000, daily award', income, 'and exact remaining balance', flush=True)
    for field in ('secure', 'stash', 'mailbox'):
        if baseline.get(field) != profile.get(field):
            raise RuntimeError(f'Unexpected change to {field} in the no-loot match')
    check_loadout(baseline['loadout'], profile['loadout'])


def check_loadout(before, after):
    # RaidOwnership tags the five initially unnumbered, non-stackable starter
    # items on the in-raid copy. A successful extraction commits their new IDs.
    if before.keys() != after.keys():
        raise RuntimeError('Tournament extraction changed the set of occupied slots')
    tagged = {'pack_1', 'rig_1', 'armor_2', 'helmet_2', 'medkit_s'}
    identifiers = set()
    for slot, old in before.items():
        actual = after[slot]
        expected = dict(old)
        if old.get('uid') is None and old['id'] in tagged:
            value = actual.get('uid')
            if not isinstance(value, str) or str(UUID(value)) != value or UUID(value).version != 4:
                raise RuntimeError('Expected a new identifier on a non-stackable starter')
            expected['uid'] = value
        if actual != expected:
            raise RuntimeError('Unexpected change to tournament inventory contents')
        if actual.get('uid') is not None:
            if actual['uid'] in identifiers:
                raise RuntimeError('Duplicate tournament inventory identifier')
            identifiers.add(actual['uid'])
    return identifiers


def walk_out(client, original=False):
    client.check_owner()
    if original:
        original_route.walk(client)
    else:
        client.session.down('w')
        try:
            time.sleep(1.38)
        finally:
            client.session.up('w')
    client.until(lambda: 'Received craftov:state 3 -> EXTRACTING' in client.log.read_text(errors='replace'),
                 'entered the permanent exit by walking', 5)
    time.sleep(.6)
    client.session.shot('extract-' + client.name[:1])
    client.expect('撤离成功')
    client.expect('行动结算')
    time.sleep(1)
    client.session.shot('summary-' + client.name[:1])
    client.session.key('Escape')
    time.sleep(.5)
    client.cmd('cv status', '大厅')
    verify_trace_state(client, 'LOBBY')


def verify_trace_state(client, expected):
    text = client.log.read_text(errors='replace')
    states = re.findall(r'^\d{2}:\d{2}:\d{2}\.\d{3} \[Render thread/DEBUG\] Received craftov:state \d+ -> ([A-Z]+)$', text, re.M)
    if not states or states[-1] != expected or text.count('Sent craftov:proof (64 bytes)') != 1:
        raise RuntimeError(f'Expected one proof and {expected} in the current competition connection')


def main():
    directory, proxy, backend, *options = sys.argv[1:]
    if options not in ([], ['--original'], ['--first-bay']):
        raise SystemExit('Unexpected competition scenario')
    original = bool(options)
    run = Path(directory).resolve()
    if (sys.platform != 'darwin' or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file()
            or run.parent != ROOT / 'build/social' or not run.name.startswith('run-')
            or not (run / 'pg-data/postmaster.pid').is_file()):
        raise SystemExit('Expected an isolated competition fixture')
    os.umask(0o077)
    game = run / 'game'
    ordinary = game / 'minestom-data/players'
    competition = game / 'competition/minestom-data/players'
    if options == ['--first-bay']:
        original_route.first_bay(ROOT / 'build/world-content', game / 'event-content')
    elif not original:
        prepare_content(game)
    (game / 'event.yml').write_text('tiers:\n  NORMAL:\n    entry-fee: 1000\n')
    client_wrapper(run, allow_pack=True, second_control=True)
    names = [prefix + secrets.token_hex(4) for prefix in ('Alpha', 'Bravo')]
    passwords = ['Px' + secrets.token_hex(12) for _ in names]
    home = run / 'client-1.21.11'
    home.mkdir()
    rows = []
    launch = [0, 0]
    with contextlib.ExitStack() as stack:
        def enter(index, *, resume=False):
            client = Client(run, '1.21.11', names[index], False, int(proxy), int(backend))
            stack.callback(client.stop)
            client.fabric = True
            stage = launch[index]
            client.shots.CONTROL_PORT = CONTROL + index
            client.shots.GAME_DIR = home / str(index) / str(stage)
            client.shots.GAME_DIR.parent.mkdir(exist_ok=True)
            client.shots.EVENT_ROUND = stage > 0
            client.log = client.shots.GAME_DIR / 'client-console.log'
            connect(client, passwords[index], returning=stage > 0, competition=stage > 0, resume=resume)
            launch[index] += 1
            return client

        for i in range(2):
            client = enter(i)
            client.cmd('inf register', '本机已登记 127.0.0.1:26230')
            time.sleep(.5)
            entries = [m for m in client.messages() if re.fullmatch(r'[a-f0-9-]{36} [A-Za-z0-9+/=]+', m)]
            if len(entries) != 1 or entries[0].split()[0] != snapshot(ordinary, names[:i+1])[names[i]]['uuid']:
                raise RuntimeError('Expected one matching public enrollment per account')
            rows.extend(entries)
            client.disconnect()
        backend = switch(game, rows)
        ordinary_files = {p.name: p.read_bytes() for p in ordinary.glob('*.json')}
        if len(ordinary_files) != 2 or list(competition.glob('*.json')):
            raise RuntimeError('The first tournament must have no existing profiles')
        print('PASS two registered accounts and an empty competition store', flush=True)
        a, b = enter(0), enter(1)
        before = snapshot(competition, names)
        a.cmd('party invite ' + b.name, '已发出邀请')
        b.cmd('party accept', '已加入小队')
        a.cmd('cv queue proving NORMAL', '已加入匹配')
        entries = [re.search(r'行动 #\d+ · proving · 小队 \d+', c.expect('行动 #')).group() for c in (a, b)]
        if entries[0] != entries[1]:
            raise RuntimeError('Expected the same competition squad')
        live = snapshot(competition, names)
        raid = live[a.name]['activeRaid']
        for n, row in zip(names, rows):
            check_raid(live[n], row.split()[0], raid)
            if live[n]['money'] != before[n]['money'] - 1000:
                raise RuntimeError('Wrong tournament entry fee')
        print('PASS same competition raid, squad and single entry fee', flush=True)
        time.sleep(2)
        if original:
            starts = original_route.check_bays(a, b)
            if options == ['--first-bay'] and starts != ((13.5, 95.5), (15.5, 96.5)):
                raise RuntimeError('Non-target spawn group, first bay required')
            before_disconnect = (game / 'console.log').stat().st_size
        a.disconnect()
        b.expect('已断线')
        b.session.clear_chat()
        b.session.shot('teammate-offline')
        # Require both clients to produce observations after the disconnect.
        if original:
            reconnect_offset = (game / 'console.log').stat().st_size
        a = enter(0, resume=True)
        a.expect(entries[0])
        verify_trace_state(a, 'RAID')
        if original:
            original_route.check_stationary(b, starts[1], before_disconnect)
        if original and original_route.check_bays(a, b, reconnect_offset) != starts:
            raise RuntimeError('Competition rejoin changed the original positions')
        now = snapshot(competition, names)
        for n in names:
            check_raid(now[n], live[n]['uuid'], raid)
            if now[n]['money'] != live[n]['money'] or now[n]['deployment'] != live[n]['deployment']:
                raise RuntimeError('Reconnection changed the saved departure or fee')
        a.session.clear_chat()
        a.session.shot('competition-rejoin')
        print('PASS fresh device check and original competition seat on reconnect', flush=True)
        for current in (a, b):
            walk_out(current, original)
            current.disconnect()
        settled = snapshot(competition, names)
        for n in names:
            check_results(settled[n], before[n], live[n]['uuid'])
        left, right = [check_loadout(before[n]['loadout'], settled[n]['loadout']) for n in names]
        if left & right:
            raise RuntimeError('Tournament players share a unique inventory identifier')
        print('PASS two walking extractions, one report and one entry fee each', flush=True)
        backend = switch(game)
        for i in range(2):
            client = enter(i)
            client.disconnect()
        after = snapshot(competition, names)
        for n in names:
            check_results(after[n], before[n], live[n]['uuid'])
            if after[n]['reports'] != settled[n]['reports'] or after[n]['loadout'] != settled[n]['loadout']:
                raise RuntimeError('Competition history changed on restart')
        if ordinary_files != {p.name: p.read_bytes() for p in ordinary.glob('*.json')}:
            raise RuntimeError('Ordinary profiles changed during the tournament')
        print('PASS two post-restart sign-ins, stable reports and byte-identical ordinary profiles', flush=True)


if __name__ == '__main__':
    def terminate(*_):
        raise SystemExit(130)
    signal.signal(signal.SIGTERM, terminate)
    main()
