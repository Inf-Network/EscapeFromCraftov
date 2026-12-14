// Two independent raids on one exported template. Only the private JVM's tick rate is accelerated.
const assert = require('node:assert/strict')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const port = 26515
const host = '127.0.0.1'
const pack = require('./model-pack')(port)
const prefix = 'al' + randomBytes(5).toString('hex')
const clients = new Set()
const tps = process.argv.includes('--realtime') ? 20 : 100
let cwd, child, closed, failure, log = ''

function listener () {
  const r = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (r.error || r.stderr || ![0, 1].includes(r.status)) throw r.error || Error(r.stderr)
  return r.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

async function wait (check, label, seconds = 0) {
  const until = Date.now() + 15000 + seconds * 20000 / tps
  while (Date.now() < until) {
    if (failure) throw failure
    if (closed) throw Error('Server exited unexpectedly')
    const value = check()
    if (value) return value
    await sleep(30)
  }
  throw Error('Timeout: ' + label)
}

async function start () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  assert.deepEqual(listener(), [])
  cwd = fs.mkdtempSync(path.join(root, 'build/raid-alerts-'))
  execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import sys, yaml
base=Path(sys.argv[1]); maps=Path('content/maps'); maps.mkdir(parents=True)
Path('content/templates').symlink_to(base/'templates', target_is_directory=True)
data=yaml.safe_load((base/'maps/proving.yml').read_text())
# Each team has an observer outside the exits. The short raid also has a real lever at spawn.
spawns=[dict(group=1, x=x, y=65, z=95.5) for x in (13.5,43.5,73.5)]
home=next(p for p in data['extracts'] if p['type']=='ALWAYS')
late=dict(id='late',name='末班出口',type='TIMED',x=73.5,y=65,z=95.5,radius=2,opens=345,seconds=10)
shared=dict(next(p for p in data['extracts'] if p['type']=='SWITCH'), x=99.5)
short=[spawns[0],dict(group=1,x=shared['x'],y=shared['y'],z=shared['z']),spawns[2]]
switches=data['switches']
for key, minutes in [('long',6), ('short',2)]:
    data.update(id=key,name=key,spawns=spawns if key=='long' else short,ai=[],bosses=[],containers=[],
                switches=[] if key=='long' else switches,
                extracts=[home,late] if key=='long' else [home,shared,dict(late,opens=102,seconds=13)])
    data['raid-minutes']=minutes
    (maps/(key+'.yml')).write_text(yaml.safe_dump(data,allow_unicode=True))
`, path.join(root, 'build/world-content')], { cwd })
  child = spawn(path.join(root, 'platform/minestom/build/install/craftov/bin/craftov'), [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    JAVA_OPTS: `-Djava.awt.headless=true -Dminestom.tps=${tps}`, CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port),
    CRAFTOV_CONTENT: 'content', CRAFTOV_WAIT_SECONDS: '1', CRAFTOV_SWITCH_SECONDS: '140', ...pack.env
  } })
  child.once('close', () => { closed = true })
  for (const stream of [child, child.stdin]) stream.on('error', e => { failure = e })
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', data => { log += data })
  await wait(() => log.includes(`${host}:${port} maps=`), 'own server', 120)
}

async function login (suffix) {
  assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
  const bot = mineflayer.createBot({ username: prefix + suffix, host, port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  const packed = suffix === 'a' || suffix === 'c'
  const loaded = packed && pack.attach(bot)
  if (!packed) bot._client.once('add_resource_pack', p => bot._client.write('resource_pack_receive', { uuid: p.uuid, result: 1 }))
  bot.on('error', e => { failure = e })
  bot.once('end', () => { if (clients.delete(bot)) failure = Error('Disconnected: ' + bot.username) })
  bot.frames = 0
  if (suffix === 'a') bot._client.on('custom_payload', ({ channel }) => {
    const reply = name => bot._client.write('custom_payload', { channel: name, data: Buffer.from([1]) })
    if (channel === 'craftov:hello') reply(channel)
    if (channel === 'craftov:hud_offer' || (channel === 'craftov:hud' && ++bot.frames % 4 === 0)) reply('craftov:hud_ack')
  })
  bot.lines = []
  bot.notices = []
  bot.warnings = []
  bot.beats = []
  bot.personal = []
  bot.on('messagestr', (line, type) => {
    if (type === 'game_info') return
    bot.lines.push(line)
    if (line.startsWith('行动剩余 ')) bot.notices.push(line)
  })
  bot._client.on('sound_effect', ({ sound, pitch }) => {
    const custom = sound.data?.soundName
    const vanilla = name => sound.soundId === bot.registry.soundsByName['block.note_block.' + name].id - 1
    if (custom === 'craftov:extract.start' || vanilla('xylophone')) bot.personal.push(custom || 'xylophone')
    if (custom === 'craftov:extract.beep' || vanilla('harp')) bot.personal.push(custom || 'harp')
    if (custom === 'craftov:raid.warning' || vanilla('bell')) bot.warnings.push(custom || 'bell')
    if (custom === 'craftov:extract.final' || vanilla('pling')) bot.beats.push({ name: custom || 'pling', pitch })
  })
  bot.saw = text => bot.lines.some(line => line.includes(text))
  bot.profile = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json'), 'utf8'))
  await wait(() => bot.saw('独立测试档案') && (!packed || loaded()), 'login and pack')
  return bot
}

function checkFinal (bot, name) {
  assert.equal(bot.beats.length, 10)
  bot.beats.forEach((beat, i) => {
    assert.equal(beat.name, name)
    assert(Math.abs(beat.pitch - (0.9 + i * 0.03)) < 0.001)
  })
}

async function party (leader, ...members) {
  for (const mate of members) {
    leader.chat('/party invite ' + mate.username)
    await wait(() => mate.saw('邀请你加入小队'), 'invite')
    mate.chat('/party accept')
    await wait(() => mate.saw('已加入小队'), 'party')
  }
}

async function run () {
  await start()
  const [a, first, c, d, e, f] = await Promise.all(['a', 'b', 'c', 'd', 'e', 'f'].map(login))
  await party(a, first, c)
  await party(d, e, f)
  a.chat('/cv queue long NORMAL')
  d.chat('/cv queue short NORMAL')
  await wait(() => [...clients].every(p => p.saw('行动 #')), 'both launches')
  const raid = a.profile().activeRaid
  assert(raid && first.profile().activeRaid === raid && c.profile().activeRaid === raid && d.profile().activeRaid !== raid)
  assert(e.profile().activeRaid === d.profile().activeRaid && f.profile().activeRaid === d.profile().activeRaid)
  const position = e.entity.position.floored().offset(-2, 1, 0)
  const lever = await wait(() => e.blockAt(position)?.name === 'lever' && e.blockAt(position), 'lever at spawn')
  await e.activateBlock(lever)
  await wait(() => e.saw('已拉下') && e.personal.length, 'switch departure countdown')
  console.log(`PASS two overlapping raids, six clients, real lever pulled, test host ${tps} TPS`)
  const five = '行动剩余 5 分钟，请尽快撤离。'
  const one = '行动剩余 60 秒 · 超时未撤离将视为失踪。'
  await wait(() => [a, first, c, d].every(p => p.warnings.length), 'parallel minute warnings', 60)
  for (const p of [a, first, c]) assert.deepEqual(p.notices, [five])
  assert.deepEqual(d.notices, [one])
  assert.deepEqual(first.warnings, ['bell'])
  assert.deepEqual(d.warnings, ['bell'])
  clients.delete(first)
  await new Promise(resolve => { first.once('end', resolve); first.quit() })
  await sleep(300)
  const b = await login('b')
  await wait(() => b.saw('· long · 小队'), 'original seat')
  assert.equal(b.profile().activeRaid, raid)
  console.log('PASS five-minute vs one-minute isolation, reconnect in the original raid')
  await wait(() => [d, e, f].every(p => p.saw('行动结算')), 'short timeout', 60)
  assert.deepEqual(e.personal, ['xylophone'])
  assert.deepEqual(f.personal, ['xylophone', 'harp', 'harp'])
  assert(f.profile().reports[0].outcome.includes('撤离成功'))
  assert.equal(f.beats.length, 10)
  assert(f.beats.every(beat => beat.name === 'pling' && beat.pitch === 1))
  checkFinal(e, 'pling')
  checkFinal(d, 'pling')
  for (const p of [a, b, c]) assert.equal(p.beats.length, 0)
  await wait(() => log.includes('Closed raid '), 'short instance reclaimed')
  assert(!d.profile().activeRaid && a.profile().activeRaid === raid)
  console.log('PASS vanilla personal countdown, ten global beats during switch wait, no cross-raid audio, short raid closed')
  await wait(() => [a, b, c].every(p => p.notices.includes(one)), 'last minute', 180)
  const frames = a.frames
  console.log('PASS last minute reached by both continuing and returning players')
  await wait(() => [...clients].every(p => p.saw('行动结算')), 'long settlement', 60)
  assert(c.profile().reports[0].outcome.includes('撤离成功'))
  assert.deepEqual(c.personal, ['craftov:extract.start'])
  assert.equal(c.beats.length, 9)
  assert(c.beats.every(beat => beat.name === 'craftov:extract.final' && beat.pitch === 1))
  checkFinal(a, 'craftov:extract.final')
  checkFinal(b, 'pling')
  checkFinal(d, 'pling')
  checkFinal(e, 'pling')
  assert.equal(f.beats.length, 10)
  for (const p of [d, e, f]) {
    assert.deepEqual(p.notices, [one])
    assert.deepEqual(p.warnings, ['bell'])
  }
  assert.deepEqual(b.notices, [one])
  assert.deepEqual(b.warnings, ['bell'])
  for (const p of [a, c]) {
    assert.deepEqual(p.notices, [five, one])
    assert.deepEqual(p.warnings, ['craftov:raid.warning', 'craftov:raid.warning'])
  }
  assert(frames > 10 && a.frames > frames, 'INF stream active through last minute')
  for (const p of clients) {
    assert.equal(p.profile().reports.length, 1)
    assert(!p.profile().deployment && !p.profile().activeRaid)
  }
  await wait(() => (log.match(/Closed raid /g) || []).length === 2, 'both instances reclaimed')
  assert.equal(new Set(log.match(/Closed raid \d+/g)).size, 2)
  assert.doesNotMatch(log, / ERROR |Sending raid alert for /)
  console.log('PASS personal countdown wins, INF and vanilla receive ten beats, no lobby leakage, both raids reclaimed')
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(p => [p.username, p.notices, p.warnings, p.personal, p.beats.map(b => b.name), p.lines.slice(-3)]), log.slice(-1200))
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (child && !closed) {
    const kill = setTimeout(() => child.kill('SIGKILL'), 20000)
    if (child.stdin.writable) child.stdin.end('stop\n')
    await new Promise(resolve => child.once('close', resolve))
    clearTimeout(kill)
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
  if (!process.exitCode) {
    assert.equal(child.exitCode, 0)
    assert.deepEqual(listener(), [])
    console.log('PASS clean shutdown and listener released')
  }
})
