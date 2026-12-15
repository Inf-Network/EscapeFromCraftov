// No proxy, game, network or existing processes required.
const { test } = require('node:test')
const assert = require('node:assert/strict')
const { spawnSync } = require('node:child_process')
const { setTimeout: sleep } = require('node:timers/promises')
const os = require('node:os')
const path = require('node:path')
const fs = require('node:fs')
const mixedProcess = require('./mixed-process')
const python = process.env.SHOTS_PYTHON || 'python3'

test('reject a mistyped combination before creating a fixture', () => {
  const result = spawnSync(process.execPath, ['social.js', '--mix'], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 2)
  assert.match(result.stderr, /Unknown argument --mix/)
  assert.equal(result.stdout, '')
})

test('probe combinations cannot silently skip requested clients or modes', () => {
  for (const args of [['--probe', '--no-fixture'], ['--mixed', '--meta-probe'], ['--probe', '--meta-probe']]) {
    const result = spawnSync(process.execPath, ['social.js', ...args], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
    assert.equal(result.status, 2)
    assert.match(result.stderr, /Choose one/)
    assert.equal(result.stdout, '')
  }
})

test('unverified and conflicting plugin versions never start a run', () => {
  for (const args of [
    ['--packetevents=2.15.0'], ['--scoreboard=latest'],
    ['--packetevents', '--packetevents=2.14.0'],
    ['--scoreboard=2.1.1', '--scoreboard=2.1.2']
  ]) {
    const result = spawnSync(process.execPath, ['social.js', ...args], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
    assert.equal(result.status, 2)
    assert.match(result.stderr, args.length === 1 ? /Unknown argument/ : /Choose a single/)
    assert.equal(result.stdout, '')
  }
})

test('limbo accepts only a standalone probe with a known client', () => {
  for (const args of [
    ['--limbo', '--mixed'], ['--limbo=26.4', '--no-fixture'], ['--limbo=latest'],
    ['--limbo-778', '--limbo'], ['--limbo-778=26.4', '--mixed'], ['--limbo-778=latest'],
    ['--limbo-778='], ['--limbo-778=26.4=26.3']
  ]) {
    const result = spawnSync(process.execPath, ['social.js', ...args], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
    assert.equal(result.status, 2)
    assert.match(result.stderr, /Use --limbo alone/)
    assert.equal(result.stdout, '')
  }
})

test('the registration platform must be loaded, solid and stable in a running world', () => {
  const code = `from limbo import platform_tick
first = platform_tick('0 64 0 true true true 75')
assert platform_tick('0 64 0 true true true 241', first) == 241
for sample in ('no-world', '0 -59 0 true false false 76', '0 64 0 false true true 76',
               '0 64 0 true false true 76', '0 64 0 true true false 76',
               '0 63 0 true true true 76', '1 64 0 true true true 76',
               '0 64 0 true true true 75', '0 64 0 true true true 74',
               '0 64 0 true true true 76 extra'):
    try:
        platform_tick(sample, first)
    except RuntimeError:
        continue
    raise AssertionError(sample)`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})

test('limbo requires matching proxy and client evidence for both outcomes', () => {
  const code = `from limbo import outcome
route = '[universalauth]: Login route: username=Entry1, protocol=26.3'
prompt = '[System] [CHAT] 请输入 /register ...'
refusal = '[initial connection] /127.0.0.1:12345 has disconnected: UniversalAuth 仅支持 Minecraft 1.20 及以上版本'
screen = 'DisconnectedScreen 无法连接至服务器'
assert outcome(route, prompt, 'Entry1', 'none') == 'REGISTRATION_PROMPT'
assert outcome(refusal, '', 'Entry2', screen) == 'UNSUPPORTED'
assert outcome(route, prompt, 'Entry2', '') is None
assert outcome(route, '', 'Entry1', '') is None
assert outcome('', '', 'Entry1', screen) is None
assert outcome(refusal, '', 'Entry2', '') is None
assert outcome('Connection reset', '', 'Entry2', screen) is None
assert outcome(refusal, prompt, 'Entry1', screen) is None
assert outcome(route, prompt, 'Entry1', screen) is None`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})

test('a late disconnect overrides an earlier limbo prompt even if the client stays open', () => {
  const code = String.raw`from limbo import outcome
route = '[universalauth]: Login route: username=Entry1, protocol=26.3'
prompt = '[System] [CHAT] 请输入 /register ...'
closed = '[initial connection] /127.0.0.1:12345 has disconnected'
for screen in ('', 'none'):
    assert outcome(route, prompt, 'Entry1', screen) == 'REGISTRATION_PROMPT'
    for event in ('Client disconnected with reason: Timed out', 'Disconnected from server'):
        console = prompt + '\n[Render thread/WARN]: ' + event
        assert outcome(route, console, 'Entry1', screen) is None, event
    for event in (closed, closed + ': Timed out', '[connected player] Entry1 (/127.0.0.1:12345) has disconnected'):
        assert outcome(route + '\n' + event, prompt, 'Entry1', screen) is None, event
    assert outcome(closed + '\n' + route, prompt, 'Entry1', screen) == 'REGISTRATION_PROMPT'
    other = '[connected player] Entry2 (/127.0.0.1:12346) has disconnected'
    assert outcome(route + '\n' + other, prompt, 'Entry1', screen) == 'REGISTRATION_PROMPT'
    assert outcome(route, prompt + '\n[CHAT] Disconnected from server', 'Entry1', screen) == 'REGISTRATION_PROMPT'`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})

test('only the exact expected identity is accepted', () => {
  const code = `from mixed import verify_identity
verify_identity('群组身份 · default · 普通玩家')
for text in ['尚未收到群组身份，使用普通玩家权限。', '群组身份 · default · 管理员', '群组身份 · staff · 普通玩家']:
    try:
        verify_identity(text)
    except RuntimeError:
        continue
    raise AssertionError(text)`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})

test('a timed-out Python runner and its TERM-resistant worker exit within the deadline', { timeout: 10000 }, async () => {
  const cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'craftov-runner-'))
  try {
    const code = `import os, signal, subprocess, sys, time
signal.signal(signal.SIGTERM, signal.SIG_IGN)
child = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(12)'])
with open('pids', 'w') as out: print(os.getpid(), child.pid, file=out)
time.sleep(12)`
    async function wait (check, what, timeout) {
      const deadline = Date.now() + timeout
      while (Date.now() < deadline) {
        if (check()) throw Error('unexpected exit')
        await sleep(20)
      }
      throw Error('Timeout: ' + what)
    }
    const start = Date.now()
    await assert.rejects(mixedProcess(python, ['-c', code], { cwd, stdio: 'ignore' }, wait,
      { timeout: 1000, grace: 300, reap: 3000 }), /Timeout: mixed vanilla clients/)
    assert(Date.now() - start < 5500, 'cleanup was not bounded')
    for (const pid of fs.readFileSync(path.join(cwd, 'pids'), 'utf8').trim().split(' ').map(Number)) {
      assert.throws(() => process.kill(pid, 0), { code: 'ESRCH' })
    }
  } finally { fs.rmSync(cwd, { recursive: true, force: true }) }
})

test('disposable account play cannot run in combination with any probe or nickname fixture', () => {
  for (const arg of ['--limbo', '--limbo-778', '--mixed', '--auth-play', '--meta-probe', '--no-fixture', '--probe', '--proxy44']) {
    const result = spawnSync(process.execPath, ['social.js', '--auth-play', arg], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
    assert.equal(result.status, 2)
    assert.match(result.stderr, /Use --auth-play alone/)
    assert.equal(result.stdout, '')
  }
})

test('returning players need the original account and deployment with exactly one final report', () => {
  const code = `from auth_play import check_raid, check_settlement, snapshot
from pathlib import Path
from tempfile import TemporaryDirectory
import json

def rejected(fn, *args):
    try:
        fn(*args)
    except RuntimeError:
        return
    raise AssertionError(fn.__name__)

live = dict(name='One', uuid='first', activeRaid='match', deployment={'raid':'match'}, reports=[])
report = dict(outcome='放弃', map='试验场')
settled = dict(name='One', uuid='first', reports=[report])
with TemporaryDirectory() as directory:
    folder = Path(directory)
    (folder / 'first.json').write_text(json.dumps(live))
    assert snapshot(folder, ['One'])['One'] == live
    rejected(snapshot, folder, ['One', 'Two'])
    (folder / 'second.json').write_text(json.dumps(dict(live, uuid='second')))
    rejected(snapshot, folder, ['One'])
    (folder / 'second.json').write_text(json.dumps(dict(live, name='Two')))
    rejected(snapshot, folder, ['One', 'Two'])
check_raid(live, 'first', 'match')
check_settlement(settled, 'first')
for change in (dict(uuid='other'), dict(activeRaid='new'), dict(deployment=None),
               dict(deployment={'raid':'new'}), dict(reports=[report])):
    rejected(check_raid, dict(live, **change), 'first', 'match')
for change in (dict(uuid='other'), dict(activeRaid='match'), dict(deployment=live['deployment']),
               dict(reports=[]), dict(reports=[report,report]), dict(reports=[dict(report, outcome='失踪')]),
               dict(reports=[dict(report, map='别处')])):
    rejected(check_settlement, dict(settled, **change), 'first')`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})

test('driver timeout, exit and failed reply never print the submitted command', () => {
  const code = `import tempfile
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch
import sdl
with tempfile.TemporaryDirectory() as directory:
    root = Path(directory)
    shots = SimpleNamespace(MACOS=True, VERSION='26.4', GAME_DIR=root, Fail=RuntimeError,
                            AgentLink=object, Session=object)
    sdl.install(shots)
    link = object.__new__(shots.AgentLink)
    link.dir = root
    marker = 'canary-do-not-print'
    for reason in ['timeout','exit','reply']:
        link.child = SimpleNamespace(poll=lambda: 2 if reason == 'exit' else None)
        if reason == 'reply':
            (root / 'reply').write_text('err ' + marker)
        with patch('sdl.time.monotonic', side_effect=[0, 50 if reason == 'timeout' else 1]):
            try:
                link.call('cmd login ' + marker)
            except RuntimeError as exc:
                assert 'canary' not in str(exc) and 'login' not in str(exc), str(exc)
            else:
                raise AssertionError(reason)`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})

test('a failed shutdown or database cleanup cannot strand client history or the pending SDL request', async () => {
  const run = fs.mkdtempSync(path.join(os.tmpdir(), 'craftov-disposable-'))
  try {
    const removed = ['client-26.4/sdl-test/request', 'rejoin-1.21.11/command_history.txt', 'guest-1.21.11/mods/sample.jar', 'bridge-key',
      'proxy/forwarding.secret', 'proxy/plugins/example.jar', 'game/minestom-data/players/test.json',
      'game/minestom-data/backups/archive.zip']
    for (const file of [...removed, 'pg-data/postmaster.pid', 'shots/test.png']) {
      fs.mkdirSync(path.dirname(path.join(run, file)), { recursive: true })
      fs.writeFileSync(path.join(run, file), 'test')
    }
    const stopped = []
    const fail = () => { throw Error('canary-do-not-print') }
    const cleanup = require('./social-cleanup')
    await assert.rejects(cleanup({ run, authPlay: true, pg: { stop: fail }, services: [{ name: 'game' }, { name: 'proxy' }],
      stop: service => { stopped.push(service.name); if (service.name === 'proxy') fail() }, listeners: () => [] }), err => {
      assert.match(err.message, /proxy shutdown.*PostgreSQL/)
      assert.doesNotMatch(err.message, /canary/)
      return true
    })
    assert.deepEqual(stopped, ['proxy', 'game'])
    for (const file of removed) assert(!fs.existsSync(path.join(run, file)), file)
    assert(fs.existsSync(path.join(run, 'pg-data/postmaster.pid')))
    assert(fs.existsSync(path.join(run, 'shots/test.png')))
  } finally { fs.rmSync(run, { recursive: true, force: true }) }
})

test('authenticated solo accepts one exact cached version and no other switches', () => {
  for (const args of [['--auth-solo'], ['--auth-solo='], ['--auth-solo=26.5'], ['--auth-solo=26.1=26.4'],
    ['--auth-solo=26.1.1', '--auth-play'], ['--limbo', '--auth-solo=26.3'],
    ['--auth-solo=26.2', '--auth-solo=26.2'], ['--auth-solo=26.4', '--no-fixture']]) {
    const result = spawnSync(process.execPath, ['social.js', ...args], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
    assert.equal(result.status, 2)
    assert.match(result.stderr, /Use --auth-solo=VERSION alone/)
    assert.equal(result.stdout, '')
  }
})

test('the solo matrix covers the pinned clients and removes every version’s input and history', async () => {
  const run = fs.mkdtempSync(path.join(os.tmpdir(), 'craftov-matrix-'))
  try {
    const versions = ['1.21.11', '26.1', '26.1.1', '26.1.2', '26.2', '26.3', '26.4']
    const result = spawnSync(python, ['-B', '-c', `from mixed import VERSIONS
from limbo import PROTOCOLS
assert set(VERSIONS) == set(PROTOCOLS)
assert all(len(digest) == 40 for digest in VERSIONS.values())
print(' '.join(VERSIONS))`], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
    assert.equal(result.status, 0, result.stderr)
    assert.deepEqual(result.stdout.trim().split(' '), versions)
    const script = fs.readFileSync(path.join(__dirname, 'auth-matrix.sh'), 'utf8')
    assert(script.includes(`for version in ${versions.join(' ')}; do`))
    for (const v of versions) {
      for (const prefix of ['client', 'rejoin']) {
        const dir = path.join(run, `${prefix}-${v}`)
        fs.mkdirSync(dir)
        fs.writeFileSync(path.join(dir, 'command_history.txt'), 'test')
      }
    }
    fs.mkdirSync(path.join(run, 'shots'))
    await require('./social-cleanup')({ run, services: [], authPlay: true, listeners: () => [] })
    assert.deepEqual(fs.readdirSync(run), ['shots'])
  } finally { fs.rmSync(run, { recursive: true, force: true }) }
})

test('ordinary INF play cannot be combined with probe flags or a second client selection', () => {
  for (const arg of ['--limbo', '--limbo-778', '--auth-play', '--inf-play', '--auth-solo=26.4', '--mixed', '--no-fixture']) {
    const result = spawnSync(process.execPath, ['social.js', '--inf-play', arg], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
    assert.equal(result.status, 2)
    assert.match(result.stderr, /Use --(?:auth-solo=VERSION|inf-play) alone/)
    assert.equal(result.stdout, '')
  }
})

test('INF needs one HUD handshake and the latest phase, with no ordinary-server device proof', () => {
  const code = String.raw`from inf_fixture import verify_trace
prefix = '12:01:30.020 [Render thread/DEBUG] '
hello = prefix + 'Replied to craftov:hello 1\n'
hud = prefix + 'Enabled INF HUD v1\n'
raid = prefix + 'Received craftov:state 2 -> RAID\n'
lobby = prefix + 'Received craftov:state 0 -> LOBBY\n'
verify_trace(hello + lobby + hud + raid, 'RAID')
verify_trace(hello + raid + hud + lobby, 'LOBBY')
for invalid in [raid + hello + hud, hello + lobby + hud, hello + raid, hello + hello + raid + hud,
                hello + raid + hud + hud, hello + raid + hud + lobby, hello + raid + hud + 'Sent craftov:proof',
                hello + hud + '[CHAT] ' + raid, hello + hud + raid.replace('DEBUG', 'INFO')]:
    try:
        verify_trace(invalid, 'RAID')
    except RuntimeError:
        continue
    raise AssertionError(invalid)`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})

test('an imported INF scenario needs a dedicated run with no path overrides', () => {
  for (const arg of ['--inf-play', '--limbo', '--mixed', '--inf-import-play', '--auth-solo=26.2', '--meta-probe']) {
    const result = spawnSync(process.execPath, ['social.js', '--inf-import-play', arg], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
    assert.equal(result.status, 2)
    assert.match(result.stderr, /Use --(?:auth-solo=VERSION|inf-import-play) alone/)
    assert.equal(result.stdout, '')
  }
})

test('local import refuses changed archives and always starts from a new instance', () => {
  const code = String.raw`from inf_fixture import import_instance
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
from inf_prepare import instance_files
from inf_update import inspect_inf
from test_inf_check import API, MC, LOADER, api, client
import offline_import
with TemporaryDirectory() as directory:
    root = Path(directory).resolve()
    jar = root / f'inf-client-{MC}-1.5.0.jar'
    jar.write_bytes(client())
    fabric = root / f'fabric-api-{API}.jar'
    fabric.write_bytes(api())
    mod = inspect_inf(jar.name, jar.read_bytes())
    source = root / 'INF-Network-1.5.0-local.mrpack'
    data = instance_files(mod, jar.read_bytes(), fabric.read_bytes())[source.name]
    with patch.object(offline_import, 'install') as install:
        for invalid in (data[:-1], data + b'1', bytes([data[0] ^ 1]) + data[1:]):
            source.write_bytes(invalid)
            try:
                import_instance(root, jar, fabric, LOADER, mod.version)
            except RuntimeError:
                pass
            else:
                raise AssertionError('Accepted a different archive')
            install.assert_not_called()
    source.write_bytes(data)
    with patch.object(offline_import, 'install') as install:
        try:
            import_instance(root, jar, fabric, LOADER, mod.version, '0' * 64)
        except RuntimeError as error:
            assert 'changed across connections' in str(error)
        else:
            raise AssertionError('An unexpected second pack was accepted')
        install.assert_not_called()
    with patch.object(offline_import, 'install', side_effect=RuntimeError('import failed')):
        try:
            import_instance(root, jar, fabric, LOADER, mod.version)
        except RuntimeError as error:
            assert str(error) == 'import failed'
        else:
            raise AssertionError('Unexpected fallback to loose JARs')
        assert not (root / 'mods').exists() and not list(root.glob('import-*'))`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})

test('enrollment is isolated from the ordinary play, import and first-screen probes', () => {
  for (const arg of ['--inf-enroll', '--inf-play', '--inf-import-play', '--auth-play', '--mixed', '--limbo-778']) {
    const result = spawnSync(process.execPath, ['social.js', '--inf-enroll', arg], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
    assert.equal(result.status, 2)
    assert.match(result.stderr, /Use --inf-enroll alone/)
    assert.equal(result.stdout, '')
  }
})

test('competition admission needs actual proof before the lobby and cannot be inferred from chat', () => {
  const code = String.raw`from enroll import check_admission
info = '12:30:01.100 [Render thread/INFO] [System] [CHAT] '
debug = '12:30:01.100 [Render thread/DEBUG] '
proof = 'Sent craftov:proof (64 bytes)'
confirmation = '比赛设备验证通过。'
hello = 'Replied to craftov:hello 1'
lobby = 'Received craftov:state 0 -> LOBBY'
valid = [debug + proof, info + confirmation, debug + hello, debug + lobby]
check_admission('\n'.join(valid))
for invalid in [[info + line for line in (proof,confirmation,hello,lobby)], valid[1:], valid + [valid[0]],
                [valid[1],valid[0],*valid[2:]], [valid[0].replace('DEBUG','INFO'),*valid[1:]],
                [valid[0], info+'sender '+confirmation, *valid[2:]], [valid[0],*valid[2:],valid[1]]]:
    try:
        check_admission('\n'.join(invalid))
    except RuntimeError:
        continue
    raise AssertionError(invalid)`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})

test('a two-player competition cannot share a session with any other scenario', () => {
  for (const arg of ['--inf-match', '--inf-enroll', '--inf-play', '--inf-import-play', '--auth-play', '--mixed', '--limbo-778', '--probe']) {
    const result = spawnSync(process.execPath, ['social.js', '--inf-match', arg], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
    assert.equal(result.status, 2)
    assert.match(result.stderr, /Use --inf-match alone/)
    assert.equal(result.stdout, '')
  }
})

test('competition reconnect must enter the raid after a new proof and handshake', () => {
  const code = String.raw`from enroll import check_admission
info = '12:30:01.100 [Render thread/INFO] [System] [CHAT] '
debug = '12:30:01.100 [Render thread/DEBUG] '
start = [debug+'Sent craftov:proof (64 bytes)', info+'比赛设备验证通过。', debug+'Replied to craftov:hello 1']
raid = debug+'Received craftov:state 2 -> RAID'
lobby = debug+'Received craftov:state 0 -> LOBBY'
check_admission('\n'.join(start+[raid]), resume=True)
for resume, rows in [(True, start+[lobby]), (False, start+[raid]), (True, start[1:]+[raid]),
                     (True, start+[raid, raid]), (True, start[:2]+[raid, start[2]])]:
    try:
        check_admission('\n'.join(rows), resume=resume)
    except RuntimeError:
        continue
    raise AssertionError(rows)`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})

test('competition extraction reconciles the fee, daily reward, report and unique starter items', () => {
  const code = String.raw`from competition_raid import check_results
from copy import deepcopy
from uuid import uuid4
account = str(uuid4())
initial = {'money': 20000, 'taskDay': 3, 'tasks': [dict(kind='EXTRACT', target=1, reward=7000),
    dict(kind='A'), dict(kind='B')], 'loadout': {'a': dict(id='pack_1'), 'b': dict(id='rig_1'),
    'c': dict(id='helmet_2', uid=str(uuid4())), 'd': dict(id='bandage', amount=2)}}
settled = deepcopy(initial)
settled.update(uuid=account, money=26000, reports=[dict(map='试验场', outcome='撤离成功')],
               stats=dict(raids=1, extracts=1, tasks_done=1))
settled['tasks'][0].update(done=True, progress=1)
for key in ('a', 'b'):
    settled['loadout'][key]['uid'] = str(uuid4())
check_results(settled, initial, account)
for patch in [dict(money=19000), dict(money=33000), dict(money=25000), dict(taskDay=4),
              dict(uuid=str(uuid4())), dict(reports=settled['reports']*2), dict(tasks=initial['tasks']),
              dict(stats=dict(raids=1, extracts=1, tasks_done=2)), dict(activeRaid=1), dict(secure=['item'])]:
    try:
        check_results(dict(settled, **patch), initial, account)
    except RuntimeError:
        continue
    raise AssertionError(patch)
for slot, patch in [('a', dict(uid=None)), ('b', dict(uid=settled['loadout']['a']['uid'])),
                    ('c', dict(uid=str(uuid4()))), ('d', dict(uid=str(uuid4()))), ('d', dict(amount=3))]:
    bad = deepcopy(settled)
    bad['loadout'][slot].update(patch)
    try:
        check_results(bad, initial, account)
    except RuntimeError:
        continue
    raise AssertionError(slot)
initial['tasks'][0]['target'] = 2
settled['tasks'][0] = dict(initial['tasks'][0], progress=1)
settled['money'] = 19000
settled['stats']['tasks_done'] = 0
check_results(settled, initial, account)`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})
