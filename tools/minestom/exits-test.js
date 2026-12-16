// Run after :platform:minestom:installDist with build/world-content from export_maps.py.
// Only the child launched here is contacted. Use PORT=26193 in the HUD worktree.
const assert = require('node:assert/strict')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const port = Number(process.env.PORT || 26181)
const modelPack = require('./model-pack')(port)
assert([26181, 26182, 26193, 26223, 26244].includes(port))
const tag = 'Exit' + randomBytes(4).toString('hex')
const bots = new Set()
let server, cwd, interrupted

// Keep the real floor, switch and YML. Move the spawn groups instead of adding a teleport command.
function fixtures () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  const original = path.join(root, 'build/world-content')
  assert(fs.existsSync(path.join(original, 'maps/proving.yml')), 'Missing build/world-content')
  cwd = fs.mkdtempSync(path.join(root, 'build/exits-'))
  return JSON.parse(execFileSync('python3', ['-c', `
from pathlib import Path
import sys, yaml, shutil, copy, json
src = Path(sys.argv[1])
out = Path('content')
(out / 'maps').mkdir(parents=True)
for name in ('craftov_tpl_proving', 'craftov_lobby'):
    shutil.copytree(src / 'templates' / name, out / 'templates' / name)
base = yaml.safe_load((src / 'maps/proving.yml').read_text())
for name, kind in [('home','ALWAYS'),('clock','TIMED'),('paid','PAID'),('broke','PAID'),
                   ('shared','SWITCH'),('light','NO_BACKPACK'),('last','LIMITED'),('closed','TIMED')]:
    data = copy.deepcopy(base)
    data['id'] = name
    data['containers'] = []
    target = next(p for p in data['extracts'] if p['type'] == kind)
    data['spawns'] = [dict(group=i, x=(99.5 if kind=='SWITCH' else target['x']),
                           y=target['y'], z=target['z']) for i in (1, 2, 3)]
    if kind == 'TIMED': target.update(opens=3, closes=(4 if name=='closed' else 16))
    if name == 'broke': target['cost'] = 900000
    if kind != 'PAID': target['seconds'] = 2
    if name == 'light':
        target['seconds'] = 4
        data['containers'] = [dict(type='test_carry', x=target['x'] + 1, y=target['y'], z=target['z'])]
    (out / 'maps' / (name+'.yml')).write_text(yaml.safe_dump(data, allow_unicode=True))
print(json.dumps({p['type']: p for p in base['extracts']}))
`, original], { cwd, encoding: 'utf8' }))
}

async function wait (check, description, timeout = 16000) {
  const end = Date.now() + timeout
  while (true) {
    if (interrupted) throw interrupted
    if (server.error) throw server.error
    if (!server.stopping && server.closed) throw Error('Unexpected server exit')
    const result = check()
    if (result) return result
    if (Date.now() > end) throw Error('Timeout: ' + description)
    await sleep(35)
  }
}

function listeners () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

async function start () {
  assert(!server || server.closed)
  assert.deepEqual(listeners(), [], `port ${port} busy`)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, JAVA_OPTS: '-Djava.awt.headless=true', LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    ...modelPack.env,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '1',
    CRAFTOV_SWITCH_SECONDS: '6', CRAFTOV_RECONNECT_SECONDS: '10'
  } })
  const run = { child, log: '' }
  server = run
  child.once('error', error => { run.error = error })
  child.stdin.on('error', error => { run.error = error })
  child.once('close', () => { run.closed = true })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => { run.log = (run.log + text).slice(-16000) })
  }
  await wait(() => run.log.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`)), 'own server', 45000)
  assert.deepEqual(listeners(), [`p${child.pid}`, `n127.0.0.1:${port}`], 'unexpected listener')
  const directory = execFileSync('lsof', ['-a', '-p', String(child.pid), '-d', 'cwd', '-Fn'], { encoding: 'utf8' })
  assert(directory.split('\n').includes('n' + fs.realpathSync(cwd)), 'wrong server directory')
}

async function stop (crash = false) {
  server.stopping = true
  if (crash) assert(server.child.kill('SIGKILL'))
  else server.child.stdin.write('stop\n')
  await wait(() => server.closed, 'stop', 30000)
  if (crash) assert.equal(server.child.signalCode, 'SIGKILL')
  else assert.equal(server.child.exitCode, 0)
  await wait(() => !bots.size, 'close clients')
}

async function login (suffix) {
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, username: tag + suffix, auth: 'offline', version: '1.21.11', viewDistance: 'tiny', logErrors: false })
  const modelsReady = modelPack.attach(bot)
  bots.add(bot)
  bot.lines = []
  bot.particles = []
  bot.on('messagestr', line => bot.lines.push(line))
  bot._client.on('world_particles', packet => bot.particles.push(packet))
  bot.hud = []
  bot._client.on('boss_bar', packet => {
    if (packet.title) bot.hud.push(JSON.stringify(packet.title))
    if (packet.action === 1) bot.hud.push('removed')
  })
  bot.on('error', error => { bot.failure = error })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  bot.once('end', () => { bots.delete(bot) })
  await message(bot, '独立测试档案')
  await wait(modelsReady, 'Craftov pack and inventory projection')
  assert.match(bot._client.uuid, /^[0-9a-f-]{36}$/i)
  bot.file = path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')
  return bot
}

function profile (bot) { return JSON.parse(fs.readFileSync(bot.file, 'utf8')) }
// These fresh runners earn only ordinary extraction XP and the matching daily contract.
function balanceBeforeRewards (bot) {
  const saved = profile(bot)
  const extracts = saved.stats.extracts ?? 0
  const contract = saved.tasks.find(task => task.kind === 'EXTRACT' && task.target <= extracts)
  const reward = contract ? 7000 * contract.target : 0
  const levelBonus = (saved.level * (saved.level + 1) / 2 - 1) * 5000
  return saved.money - reward - levelBonus
}

function message (bot, text, from = 0) {
  return wait(() => {
    if (bot.failure) throw bot.failure
    if (!bots.has(bot)) throw Error('Client disconnected')
    return bot.lines.slice(from).find(line => line.includes(text))
  }, `${bot.username}: ${text}`)
}

async function hud (bot, text) {
  await wait(() => bot.hud.some(line => line.includes(text)), `${bot.username} HUD ${text}`)
  assert(!bot.hud.includes('removed'), `HUD cleared prematurely for ${bot.username}`)
}

async function command (bot, cmd, reply) {
  const from = bot.lines.length
  bot.chat('/cv ' + cmd)
  return message(bot, reply, from)
}

async function deploy (bot, map, tier = 'NORMAL') {
  bot.lines.length = 0
  bot.particles.length = 0
  bot.hud.length = 0
  await command(bot, `queue ${map} ${tier}`, `· ${map} · 小队`)
  assert.equal(profile(bot).deployment.map, map)
  return profile(bot).activeRaid
}

async function walk (bot, x, z) {
  const pos = bot.entity.position
  await bot.look(Math.atan2(pos.x - x, pos.z - z), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - x, bot.entity.position.z - z) < 0.65, 'walk', 5000)
  } finally { bot.clearControlStates() }
}

async function leave (bot) { await command(bot, 'leave confirm', '已放弃本次行动') }
async function success (bot) {
  await message(bot, '撤离成功')
  assert.equal(profile(bot).activeRaid ?? null, null)
}

function waitForWindow (bot) {
  let opened
  bot.once('windowOpen', window => { opened = window })
  return wait(() => opened, 'inventory contents')
}

// Every exit is at the same elevation. Match the actual center or ring before checking height.
function dustAt (bot, exit, height, radius = 0) {
  return bot.particles.some(p => p.particle.type === 'dust' && Math.abs(p.y - exit.y - height) < .01 &&
    Math.abs(Math.hypot(p.x - exit.x, p.z - exit.z) - radius) < .01)
}

function insideView (bot, exit) {
  assert(dustAt(bot, exit, .15, exit.radius), `${bot.username} missing ${exit.id} ring`)
  assert(dustAt(bot, exit, 10.5), `${bot.username} missing ${exit.id} beam tip`)
  assert(!dustAt(bot, exit, 1.5), `${bot.username} received ${exit.id} beam at eye height inside the ring`)
}

function outsideView (bot, exit) {
  for (let i = 0; i < 8; i++) {
    assert(dustAt(bot, exit, i * 1.5), `${bot.username} missing ${exit.id} beam at +${i * 1.5}`)
  }
}

async function exercise () {
  const exits = fixtures()
  await start()
  let a = await login('A')
  const b = await login('B'), c = await login('C'), timed = await login('D')
  await Promise.all([deploy(a, 'home'), deploy(b, 'clock'), deploy(timed, 'closed')])
  await command(a, 'exits', '限员撤离点')
  await hud(b, '限时撤离点')
  await hud(b, '秒后开放')
  await success(a)
  insideView(a, exits.ALWAYS)
  outsideView(a, exits.PAID)
  outsideView(a, exits.LIMITED)
  await message(b, '现已开放')
  await success(b)
  await hud(timed, '已关闭')
  await command(timed, 'exits', '已关闭')
  await leave(timed)
  console.log('PASS always, particles, timed opening and closing during hold')

  await Promise.all([deploy(a, 'paid'), deploy(b, 'broke'), deploy(c, 'light')])
  await message(a, '撤离时扣除')
  await hud(a, '付费 ◈5000')
  await hud(b, '余额不足')
  await hud(c, '无法携带背包')
  await command(b, 'exits', '余额不足')
  await command(c, 'exits', '无法携带背包')
  await sleep(1200)
  await walk(a, 101.5, 26.5)
  assert.equal(balanceBeforeRewards(a), 150000)
  const from = a.lines.length
  await walk(a, 106.5, 26.5)
  await message(a, '撤离时扣除', from)
  await sleep(4200)
  assert(profile(a).activeRaid, 'hold was not reset after leaving')
  await success(a)
  assert.equal(balanceBeforeRewards(a), 145000)
  assert.equal(profile(a).stats.extracts, 2)
  assert.equal(balanceBeforeRewards(b), 150000)
  assert(profile(b).activeRaid && profile(c).activeRaid)
  await Promise.all([leave(b), leave(c)])
  console.log('PASS paid hold reset, exactly one debit, insufficient funds and worn backpack')

  const raids = await Promise.all([deploy(a, 'last'), deploy(b, 'last'), deploy(c, 'last')])
  assert.equal(new Set(raids).size, 1)
  await hud(a, '余 2/2 人')
  await wait(() => [a, b, c].filter(bot => bot.lines.some(line => line.includes('撤离成功'))).length === 2, 'last seats')
  const stranded = [a, b, c].find(bot => profile(bot).activeRaid)
  await hud(stranded, '名额已满')
  await command(stranded, 'exits', '名额已满')
  await leave(stranded)
  console.log('PASS two shared places for three players')

  require('./eligible')(cwd, tag + 'X')
  const expert = await login('X')
  const [one, two, other] = await Promise.all([deploy(a, 'shared'), deploy(b, 'shared'), deploy(expert, 'shared', 'SECRET')])
  assert.equal(one, two)
  assert.notEqual(one, other)
  const position = a.entity.position.floored().offset(-2, 1, 0)
  const lever = await wait(() => a.blockAt(position)?.name === 'lever' && a.blockAt(position), 'real lever')
  const gate = exits.SWITCH
  await walk(b, gate.x, gate.z)
  await a.activateBlock(lever)
  await Promise.all([message(a, '已拉下'), message(b, '已拉下')])
  await wait(() => a.blockAt(position).getProperties().powered, 'powered lever')
  assert(!expert.blockAt(position).getProperties().powered)
  await a.activateBlock(lever)
  await message(a, '已经开启')
  await hud(b, '电闸发车')
  // The lever stand is seven blocks from the beam. Step sideways until A is beyond
  // the eight-block approach zone, then compare fresh packets with B in the circle.
  await walk(a, gate.x - 7, gate.z - 6)
  const distance = bot => Math.hypot(bot.entity.position.x - gate.x, bot.entity.position.z - gate.z)
  assert(distance(a) > 8 && distance(b) < gate.radius, 'expected a distant and an inside viewer')
  a.particles.length = b.particles.length = 0
  await wait(() => dustAt(a, gate, 10.5) && dustAt(b, gate, 10.5), 'shared exit beam for both viewers', 1800)
  insideView(b, gate)
  outsideView(a, gate)
  await Promise.all([a, expert].map(bot => walk(bot, gate.x, gate.z)))
  await hud(a, '电闸发车')
  await hud(expert, '需要先开启试验场电闸')
  await command(expert, 'exits', '需要先开启')
  await Promise.all([success(a), success(b)])
  assert(!expert.lines.some(line => line.includes('已拉下')) && profile(expert).activeRaid)
  await message(expert, '需要先开启试验场电闸')
  await leave(expert)
  console.log('PASS real lever, duplicate pull, shared departure and same-map isolation')

  // Rejoining in the circle keeps the seat, but never the time already spent standing there.
  const again = await deploy(a, 'paid')
  await message(a, '撤离时扣除')
  await sleep(2400)
  const old = a
  old.quit()
  await wait(() => !bots.has(old), 'logout')
  await sleep(400)
  a = await login('A')
  await message(a, '撤离时扣除')
  assert.equal(profile(a).activeRaid, again)
  await sleep(3900)
  assert.equal(balanceBeforeRewards(a), 145000)
  assert.equal(profile(a).activeRaid, again)
  await success(a)
  assert.equal(balanceBeforeRewards(a), 140000)
  console.log('PASS reconnect restarts personal countdown and charges once')

  // Unequip through the real stash UI. No file edits or pre-seeded item records.
  const empty = await login('E')
  const equipped = profile(empty)
  const stash = waitForWindow(empty)
  empty.chat('/cv stash')
  const panel = await stash
  const pack = equipped.loadout['36']
  assert.equal(panel.slots[42].componentMap.get('item_model').data, 'craftov:' + pack.id)
  const changed = waitForWindow(empty)
  await empty.clickWindow(42, 0, 0)
  empty.closeWindow(await changed)
  await wait(() => !profile(empty).loadout['36'], 'unequipped backpack')
  const stored = [...equipped.stash, pack]
  assert.deepEqual(profile(empty).stash, stored)
  await deploy(empty, 'light')
  await success(empty)
  assert.deepEqual(profile(empty).stash, stored)
  assert(!profile(empty).loadout['36'])
  console.log('PASS no-backpack extraction after stashing exactly one backpack')

  // Re-enter without a pack, let the hold start, and equip a borrowed one during the countdown.
  const live = await deploy(empty, 'light')
  await hud(empty, '撤离中')
  const hit = await wait(() => Object.values(empty.entities).find(entity => entity.name === 'interaction' &&
    entity.position.distanceTo(empty.entity.position) < 2), 'nearby sample crate')
  const opened = waitForWindow(empty)
  await empty.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  const samples = await opened
  const index = samples.slots.slice(0, samples.inventoryStart).findIndex(item =>
    item?.componentMap.get('item_model')?.data === 'craftov:pack_1')
  assert(index >= 0)
  const refreshed = waitForWindow(empty)
  await empty.clickWindow(index, 0, 0)
  empty.closeWindow(await refreshed)
  await command(empty, 'exits', '无法携带背包')
  await sleep(4300)
  assert.equal(profile(empty).activeRaid, live)
  assert(!profile(empty).loadout['36'])
  assert.equal(profile(empty).stats.extracts, 1)
  await leave(empty)
  assert.deepEqual(profile(empty).stash, stored)
  console.log('PASS equipping a pack during a live no-backpack countdown blocks extraction')
  await stop()
  await start()
  a = await login('A')
  for (const crash of [false, true]) {
    const before = profile(a)
    await deploy(a, 'paid')
    await message(a, '撤离时扣除')
    await stop(crash)
    await start()
    a = await login('A')
    const after = profile(a)
    assert.equal(after.money, before.money)
    assert.equal(after.stats.extracts, before.stats.extracts)
    assert.equal(after.mail.length, before.mail.length + 1)
    assert.equal(after.mail.at(-1).money, 5000)
    assert.equal(after.activeRaid ?? null, null)
    assert.deepEqual(after.loadout, before.loadout)
    console.log('PASS interrupted payment', crash ? 'crash' : 'stop')
  }
  await stop()
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
exercise().catch(error => {
  console.error(error, server?.log)
  for (const bot of bots) console.error(bot.username, bot.entity?.position, bot.lines.slice(-8))
  process.exitCode = 1
}).finally(async () => {
  for (const bot of bots) bot.quit()
  if (server && !server.closed) {
    server.child.stdin.write('stop\n')
    for (let i = 0; i < 300 && !server.closed; i++) await sleep(100)
    if (!server.closed) server.child.kill('SIGKILL')
  }
  if (cwd && (!server || server.closed)) fs.rmSync(cwd, { recursive: true, force: true })
})
