// node tools/minestom/guards-test.js after :platform:minestom:installDist and the original map export.
// --current-ai recompiles only the guard classes into the private fixture when the shared install is older.
// Only the JVM launched below owns the fixture, accounts, console and loopback listener.
const assert = require('node:assert/strict')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { createHash, randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const dist = path.join(root, 'platform/minestom/build/install/craftov')
const currentAI = process.argv[2] === '--current-ai'
const night = process.argv[2] === '--night'
const graphic = process.argv[2] === '--graphic'
assert.equal(process.argv.length, currentAI || night || graphic ? 3 : 2, 'Usage: node tools/minestom/guards-test.js [--current-ai|--night|--graphic]')
const host = '127.0.0.1'
const port = 26189
const atlas = require('../../platform/minestom/src/main/resources/hud/atlas.json')
const modelPack = require('./model-pack')(port, atlas.sha1)
const tag = 'Guard' + randomBytes(4).toString('hex')
const bots = []
const x = 109.5, spawnZ = night ? 58.5 : 78.5, postZ = 34.5, exitZ = 30.5
let cwd, child, failure, closed, stopping
let log = ''

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

async function wait (check, what, timeout = 12000) {
  const end = Date.now() + timeout
  while (true) {
    if (failure) throw failure
    if (closed) throw Error('Own Minestom process exited')
    const result = check()
    if (result) return result
    if (Date.now() >= end) throw Error(`Timeout waiting for ${what}`)
    await sleep(25)
  }
}

async function start () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  assert.deepEqual(listener(), [], '26189 already in use')
  const jar = path.join(dist, 'lib/minestom.jar')
  console.log('Minestom app SHA-256', createHash('sha256').update(fs.readFileSync(jar)).digest('hex'))
  cwd = fs.mkdtempSync(path.join(root, 'build/guards-'))
  // The fixture uses a different map id and therefore does not inherit proving's daylight override.
  fs.writeFileSync(path.join(cwd, 'game.yml'), `events:\n  night-chance: ${night ? '1.0' : '0.0'}\n`)
  // The east strip is flat and unobstructed. Only the copied YML changes, never the regions.
  execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import sys, yaml, shutil
src = Path(sys.argv[1])
x, start, post, end = map(float, sys.argv[2:])
out = Path('content')
(out / 'maps').mkdir(parents=True)
for name in ('craftov_tpl_proving', 'craftov_lobby'):
    shutil.copytree(src / 'templates' / name, out / 'templates' / name)
data = yaml.safe_load((src / 'maps/proving.yml').read_text())
assert data['template'] == 'craftov_tpl_proving'
exit_point = next(p for p in data['extracts'] if p['type'] == 'ALWAYS')
exit_point.update(x=x, y=65, z=end, seconds=2, radius=1.5, chance=1)
data.update(id='guardcheck', spawns=[dict(group=1, x=x, y=65, z=start, yaw=180)],
            ai=[dict(x=x, y=65, z=post, count=1, radius=3, kind='guard')],
            bosses=[], extracts=[exit_point], switches=[], containers=[])
(out / 'maps/guardcheck.yml').write_text(yaml.safe_dump(data, allow_unicode=True))
`, path.join(root, 'build/world-content'), ...[x, spawnZ, postZ, exitZ].map(String)], { cwd })
  let launcher = path.join(dist, 'bin/craftov')
  const args = []
  if (currentAI) {
    const dir = path.join(root, 'platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/encounter/ai')
    const lib = path.join(dist, 'lib/*')
    const classes = path.join(cwd, 'classes')
    const sources = fs.readdirSync(dir).filter(s => s.endsWith('.java')).sort().map(s => path.join(dir, s))
    execFileSync('javac', ['-J-Djava.awt.headless=true', '-proc:none', '-cp', lib, '-d', classes, ...sources], { cwd })
    console.log('Using private build of', sources.map(file => path.basename(file)).join(', '))
    launcher = 'java'
    args.push('-Djava.awt.headless=true', '-cp', classes + path.delimiter + lib, 'net.infnetwork.snowball.craftov.minestom.Server')
  }
  child = spawn(launcher, args, { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, JAVA_OPTS: '-Djava.awt.headless=true',
    LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd, CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port),
    ...(graphic ? modelPack.env : {}),
    CRAFTOV_CONTENT: path.join(cwd, 'content'), CRAFTOV_WAIT_SECONDS: '1', CRAFTOV_GAME_CONFIG: 'game.yml'
  } })
  child.once('error', error => { failure = error })
  child.once('close', () => { closed = true })
  child.stdin.on('error', error => { if (!stopping) failure = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => { log += text })
  }
  await wait(() => /^Done \(.*\)! Craftov .* 127\.0\.0\.1:26189 maps=\[guardcheck\]/m.test(log), 'own exported map', 45000)
  assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
}

async function login (suffix) {
  const username = tag + suffix
  require('./eligible')(cwd, username)
  const bot = mineflayer.createBot({ host, port, username, version: '1.21.11', auth: 'offline', viewDistance: 8, logErrors: false })
  bots.push(bot)
  bot.lines = []
  const ready = graphic ? modelPack.attach(bot) : null
  bot.scores = 0
  if (graphic) {
    let active = false
    bot._client.on('boss_bar', packet => {
      if (packet.action === 1) active = false
      if (!packet.title) return
      const visible = modelPack.text(packet.title).includes('已击败 敌方守卫')
      if (visible && !active) bot.scores++
      active = visible
    })
  }
  bot.seen = new Set()
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.on('entitySpawn', entity => { if (entity.name === 'husk') bot.seen.add(entity.id) })
  for (const event of ['error', 'end', 'kicked']) {
    bot.on(event, value => { if (!stopping) failure ??= Error(`${username} ${event}: ${String(value)}`) })
  }
  bot.ask = (command, pattern) => {
    const start = bot.lines.length
    if (command) bot.chat('/cv ' + command)
    return wait(() => bot.lines.slice(start).find(line => pattern.test(line)), `${username} ${pattern}`)
  }
  await bot.ask('', /独立测试档案/)
  if (ready) await wait(ready, 'compatible atlas loaded')
  assert.match(bot._client.uuid, /^[a-f0-9-]{36}$/i)
  bot.profile = () => {
    const profile = JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json'), 'utf8'))
    assert.equal(profile.name, username)
    assert.equal(profile.uuid, bot._client.uuid)
    return profile
  }
  return bot
}

async function health (bot) {
  const line = await bot.ask('vitals', /生命 [\d.]+\/100/)
  assert.match(line, /正常/)
  return Number(line.match(/生命 ([\d.]+)/)[1])
}

const near = (pos, z, tolerance) => Math.hypot(pos.x - x, pos.y - 65, pos.z - z) < tolerance
const guards = bot => Object.values(bot.entities).filter(e => e.name === 'husk')

async function deploy (bot) {
  // CONFIDENTIAL has an exact 1.0 population multiplier. One spawn group fills one raid.
  const line = await bot.ask('queue guardcheck CONFIDENTIAL', /行动 #\d+ · guardcheck · 小队 1/)
  bot.raid = Number(line.match(/行动 #(\d+)/)[1])
  await wait(() => near(bot.entity.position, spawnZ, 0.3), 'spawn')
  await wait(() => bot.blockAt(bot.entity.position.offset(0, -1, 0))?.boundingBox === 'block', 'exported floor')
  bot.key = bot.profile().activeRaid
  assert(bot.key)
  assert.equal(await health(bot), 100)
}

async function walk (bot, z) {
  const pos = bot.entity.position
  await bot.look(Math.atan2(pos.x - x, pos.z - z), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => near(bot.entity.position, z, 0.32), `${bot.username} walk to ${z}`, 18000)
  } finally {
    bot.clearControlStates()
  }
  await sleep(250)
  assert(near(bot.entity.position, z, 0.8), `Stopped at ${bot.entity.position}`)
}

async function wake (bot) {
  // Both variants follow the same six-block route from their respective spawn.
  await walk(bot, spawnZ - 6)
  if (night) {
    await wait(() => bot.lines.some(s => s.includes('夜间行动')), 'night fixture')
  }
  const npc = await wait(() => guards(bot).find(e => near(e.position, postZ, 0.5)), 'nearby guard')
  assert.deepEqual([...bot.seen], [npc.id])
  return npc
}

async function counts (raids) {
  const start = log.length
  child.stdin.write('list\n')
  await wait(() => log.slice(start).includes(`在线 2 · 活动对局 ${raids} · 保留席位 ${raids}`), `list ${raids}`)
}

async function fight (bot, npc) {
  await walk(bot, postZ + 2.5)
  await wait(() => bot.health < 20, 'virtual damage mirrored to vanilla hearts', 25000)
  const hp = await health(bot)
  assert(hp > 0 && hp < 100)
  assert.equal(bot.profile().activeRaid, bot.key)
  for (let i = 0; i < 12 && bot.entities[npc.id]; i++) {
    assert(bot.entity.position.distanceTo(npc.position) < 3, 'NPC outside interaction range')
    await bot.lookAt(npc.position.offset(0, 1.3, 0), true)
    await sleep(120)
    bot.attack(npc)
    await sleep(480)
  }
  await wait(() => !bot.entities[npc.id] && (graphic ? bot.scores > 0 : bot.lines.includes('已击败敌方守卫。')), 'NPC defeat')
  assert.equal(bot.lines.filter(s => s === '已击败敌方守卫。').length, graphic ? 0 : 1)
  assert.equal(bot.scores, graphic ? 1 : 0)
  console.log('PASS virtual health and guard defeat', { hp, npc: npc.id })
}

async function exercise () {
  const [a, b] = await Promise.all([login('A'), login('B')])
  await Promise.all([deploy(a), deploy(b)])
  assert.notEqual(a.raid, b.raid)
  assert.notEqual(a.key, b.key)
  await counts(2)
  await sleep(700)
  assert.equal(a.seen.size + b.seen.size, 0, 'guards active before approach')
  const first = await wake(a)
  assert.equal(b.seen.size, 0, 'other raid woke too')
  const other = await wake(b)
  assert.notEqual(first.id, other.id)
  console.log('PASS separate activation in raids', a.raid, b.raid)
  await fight(a, first)
  await walk(a, exitZ)
  await wait(() => a.lines.some(line => line.includes('撤离成功')), 'extraction')
  await a.ask('status', /^大厅$/)
  const saved = a.profile()
  assert.equal(saved.activeRaid ?? null, null)
  assert.equal(saved.deployment ?? null, null)
  assert.equal(saved.stats.ai_kills, 1)
  assert.equal(saved.stats.extracts, 1)
  assert.equal(saved.stats.deaths ?? 0, 0)
  await wait(() => log.includes(`Closed raid ${a.raid}`), 'first raid closed')
  await counts(1)
  assert.equal(await health(b), 100, 'spawn protection expired in the other instance')
  assert.equal(b.profile().activeRaid, b.key)
  assert.equal(b.entities[other.id], other)
  assert.deepEqual([...a.seen], [first.id])
  assert.deepEqual([...b.seen], [other.id])
  console.log('PASS extracted with one AI credit, second raid still intact')
  await b.ask('leave confirm', /已放弃本次行动/)
  await wait(() => log.includes(`Closed raid ${b.raid}`) && !b.entities[other.id], 'live guard removed at close')
  await counts(0)
  assert.equal(b.profile().stats.ai_kills ?? 0, 0)
  assert.equal(b.scores, 0, 'score leaked to a separate raid')
  assert.equal(a.scores, graphic ? 1 : 0, 'extra guard receipt')
  assert.equal(b.profile().activeRaid ?? null, null)
  assert.deepEqual(a.profile(), saved)
  assert.equal((log.match(/Closed raid \d+/g) || []).length, 2)
  console.log('PASS both raids closed once, zero remaining seats')
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
async function run () {
  try {
    await start()
    await exercise()
  } finally {
    stopping = true
    for (const bot of bots) bot.quit()
    if (child && !closed) {
      child.stdin.end('stop\n')
      for (let i = 0; i < 200 && !closed; i++) await sleep(100)
      if (!closed) {
        await new Promise(resolve => {
          child.once('close', resolve)
          child.kill('SIGKILL')
        })
      }
    }
    if (cwd && (!child || closed)) fs.rmSync(cwd, { recursive: true, force: true })
  }
  assert.equal(child.exitCode, 0)
  assert.doesNotMatch(log, /\bERROR\b|Exception/)
  assert.deepEqual(listener(), [])
  console.log('PASS clean shutdown and port release')
}
run().catch(error => {
  console.error(error, log.slice(-3000))
  for (const bot of bots) console.error(bot.username, bot.entity?.position, bot.lines.slice(-6), [...bot.seen])
  process.exitCode = 1
})
