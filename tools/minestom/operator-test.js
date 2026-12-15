// node tools/minestom/operator-test.js after :platform:minestom:installDist.
// Four vanilla clients, two parties, one exported proving ground. Read only the profiles this run creates.
const assert = require('node:assert/strict')
const { spawn, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const port = Number(process.env.PORT || 26222)
assert([26222, 26223, 26224, 26244, 27065].includes(port))
assert(process.argv.length === 2 || (process.argv.length === 3 && ['--far', '--lifecycle'].includes(process.argv[2])))
const lifecycle = process.argv.includes('--lifecycle')
const far = process.argv.includes('--far')
const prefix = 'ops' + randomBytes(4).toString('hex')
const clients = []
const { Vec3 } = fromBot('vec3')
const nbt = fromBot('prismarine-nbt')
let cwd, child, closed, stopping, failure
let log = ''

async function wait (check, what, timeout = 12000) {
  const deadline = Date.now() + timeout
  while (true) {
    if (failure) throw failure
    if (!stopping && (closed || child.exitCode != null || child.signalCode != null)) throw Error('Minestom exited')
    const result = check()
    if (result) return result
    if (Date.now() >= deadline) throw Error(`Timeout waiting for ${what}`)
    await sleep(25)
  }
}

// Keep both squads random within the chosen geometry. Never edit the exported map.
function scanFixture () {
  const content = path.join(cwd, 'scan')
  const source = path.join(root, 'build/world-content')
  fs.mkdirSync(path.join(content, 'maps'), { recursive: true })
  fs.symlinkSync(path.join(source, 'templates'), path.join(content, 'templates'), 'dir')
  execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import sys, yaml
source, dest, second = sys.argv[1:]
data = yaml.safe_load(Path(source).read_text())
groups = (1, int(second))
points = [p for p in data['spawns'] if p['group'] in groups]
if any(sum(p['group'] == g for p in points) != 3 for g in groups):
    raise ValueError('Expected two complete spawn groups on the exported map')
data['spawns'] = points
Path(dest).write_text(yaml.safe_dump(data, allow_unicode=True, sort_keys=False))
`, path.join(source, 'maps/proving.yml'), path.join(content, 'maps/proving.yml'), far ? '4' : '2'])
  return content
}

async function start () {
  fs.accessSync(launcher, fs.constants.X_OK)
  if (!lifecycle) fs.accessSync(path.join(root, 'build/world-content/maps/proving.yml'), fs.constants.R_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/operator-'))
  child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, JAVA_OPTS: '-Djava.awt.headless=true',
    LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd, CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port),
    CRAFTOV_MAX_SQUADS: '2', CRAFTOV_WAIT_SECONDS: '5', CRAFTOV_CONTENT: lifecycle ? path.join(cwd, 'practice') : scanFixture()
  } })
  child.once('error', error => { failure = error })
  child.stdin.on('error', error => { failure = error })
  child.once('close', () => { closed = true })
  let stdout = ''
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => {
      log = (log + text).slice(-6000)
      if (stream === child.stdout) stdout = (stdout + text).slice(-6000)
    })
  }
  // A port collision must fail before any client connects.
  await wait(() => stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=[`) && line.includes('proving')), 'own server', 45000)
  const listener = execFileSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  assert.deepEqual(listener.trim().split('\n').filter(line => /^[pn]/.test(line)), [`p${child.pid}`, `n127.0.0.1:${port}`])
}

function message (bot, pattern, from = 0) {
  return wait(() => bot.lines.slice(from).find(line => pattern.test(line)), `${bot.username} ${pattern}`)
}

async function login (suffix) {
  const username = prefix + suffix
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', username, viewDistance: 'tiny' })
  clients.push(bot)
  bot.lines = []
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.pages = []
  bot._client.on('show_dialog', packet => bot.pages.push(nbt.simplify(packet.dialog.data)))
  bot.page = async (command, title) => {
    const count = bot.pages.length
    bot.chat(command)
    await wait(() => bot.pages.length > count && !bot.pages.at(-1).title.text.startsWith('新手指引'), title)
    const page = bot.pages.at(-1)
    assert(page.title.text.includes(title), page.title.text)
    return page
  }
  bot.glass = []
  bot._client.on('block_change', packet => {
    if (packet.type === bot.registry.blocksByName.tinted_glass.defaultState) bot.glass.push(new Vec3(packet.location.x, packet.location.y, packet.location.z))
  })
  bot.on('error', error => { if (!stopping) failure ??= error })
  bot.on('kicked', reason => { if (!stopping) failure ??= Error(`${username} kicked: ${JSON.stringify(reason)}`) })
  bot.once('end', () => {
    bot.ended = true
    if (!stopping && !bot.loggingOut) failure ??= Error(`${username} disconnected`)
  })
  bot.ask = (command, pattern) => {
    const from = bot.lines.length
    bot.chat(command)
    return message(bot, pattern, from)
  }
  await message(bot, /独立测试档案/)
  assert.match(bot._client.uuid, /^[a-f0-9-]{36}$/i)
  bot.file = path.join(cwd, 'minestom-data', 'players', bot._client.uuid + '.json')
  return bot
}

function profile (bot) {
  const saved = JSON.parse(fs.readFileSync(bot.file, 'utf8'))
  assert.equal(saved.uuid, bot._client.uuid)
  assert.equal(saved.name, bot.username)
  return saved
}

function action (page, label) {
  const button = page.actions.find(b => b.label === label)
  assert(button, JSON.stringify(page.actions))
  return button.action.command
}

const marks = bot => Object.values(bot.entities).filter(e => e.name === 'text_display' && JSON.stringify(e.metadata).includes('◆'))
const swap = bot => bot._client.write('block_dig', { status: 6, location: { x: 0, y: 0, z: 0 }, face: 0, sequence: 0 })

async function exercise () {
  const [a, b, c, d] = await Promise.all(['a', 'b', 'c', 'd'].map(login))
  await a.ask('/cv skill', /技能只能在行动中使用/)
  const main = await a.page('/cv', '战术终端')
  const menu = await a.page(action(main, '干员'), '干员')
  const select = action(menu, '白鸮 · 支援')
  const chosen = await a.page(select, '干员')
  assert(JSON.stringify(chosen.body).includes('急救脉冲'))
  assert.equal(profile(a).operator, 'medic')
  await b.page('/cv operator', '干员')
  b.chat(select)
  a.chat(select)
  await b.ask('/cv operator recon', /已选择干员 听潮/)
  await c.ask('/cv operator engineer', /已选择干员 铁砧/)
  await d.ask('/cv operator vanguard', /已选择干员 掠影/)
  assert.equal(a.pages.at(-1), chosen)
  for (const [leader, mate] of [[a, b], [c, d]]) {
    await leader.ask(`/party invite ${mate.username}`, /已发出邀请/)
    await mate.ask('/party accept', /已加入小队/)
  }
  await a.ask('/cv queue proving NORMAL', /已加入匹配/)
  await b.ask('/cv operator engineer', /大厅未排队/)
  await c.ask('/cv queue proving NORMAL', /已加入匹配/)
  await Promise.all(clients.map(bot => message(bot, /行动 #\d+ · proving · 小队 \d+/)))
  assert.equal(new Set(clients.map(bot => profile(bot).activeRaid)).size, 1)
  assert(profile(a).activeRaid)
  await a.ask('/cv operator engineer', /大厅未排队/)
  await a.ask('/cv skill', /技能 · 急救脉冲/)
  await message(b, /的急救脉冲/)
  assert(!c.lines.some(x => x.includes('急救脉冲')))
  await a.ask('/cv skill', /技能冷却中 \d+s/)
  console.log('PASS terminal selection, durable lobby choice, queue/raid lock, pulse and cooldown')

  const raid = await b.page('/cv operator', '行动终端')
  assert(JSON.stringify(raid.body).includes(a.username))
  assert(!JSON.stringify(raid.body).includes(c.username))
  const trigger = action(raid, '释放技能')
  const distances = [c, d].map(enemy => b.entity.position.distanceTo(enemy.entity.position))
  assert(distances.every(distance => far ? distance > 85 && distance < 95 : distance > 25 && distance < 35), distances)
  await b.ask(trigger, /技能 · 声纹扫描/)
  await message(b, far ? /声纹扫描：标记了 0 个目标/ : /声纹扫描：标记了 2 个目标/)
  if (far) assert.equal(marks(a).length + marks(b).length, 0)
  else await wait(() => marks(a).length >= 2 && marks(b).length >= 2, 'private moving scan marks')
  console.log('PASS measured scan distances', distances.map(x => x.toFixed(2)), far ? 'outside' : 'inside')
  assert.equal(marks(c).length + marks(d).length, 0)
  b.chat(trigger)
  await b.ask('/cv skill', /技能冷却中/)
  assert.equal(b.lines.filter(x => x.includes('技能冷却中')).length, 1)
  swap(d)
  await sleep(200)
  assert(!d.lines.some(x => x.includes('技能 · 掠步')))
  d.setControlState('sneak', true)
  await sleep(300)
  swap(d)
  await message(d, /技能 · 掠步/)
  d.setControlState('sneak', false)
  await d.ask('/cv skill', /技能冷却中/)
  await c.ask('/cv skill', /技能 · 部署掩体/)
  await wait(() => c.glass.length >= 6 && d.glass.length >= 6, 'temporary glass')
  assert(c.glass.some(pos => c.blockAt(pos)?.name === 'tinted_glass'))
  await c.ask('/cv skill', /技能冷却中/)
  const expected = far ? 0 : 2
  assert.deepEqual([marks(a).length, marks(b).length], [expected, expected], 'exact visible count before disconnect')
  b.loggingOut = true
  b.quit()
  await wait(() => b.ended, 'disconnect')
  const again = await login('b')
  await message(again, /行动 #\d+ · proving/)
  await again.ask('/cv skill', /技能冷却中/)
  assert.equal(profile(again).operator, 'recon')
  assert.equal(marks(again).length, 0, 'old viewer registration followed a new connection')
  await wait(() => !marks(a).length, 'scan expiration for remaining teammate')
  assert.equal(marks(c).length + marks(d).length, 0)
  console.log('PASS private scan, stale token, sneak + F and temporary cover')
  await wait(() => c.glass.every(pos => c.blockAt(pos)?.name === 'air'), 'cover expiration', 18000)
  console.log('PASS reconnect keeps cooldown and original seat, cover expires')
  a.glass.length = 0
  const previous = profile(a).activeRaid
  await a.ask('/cv leave confirm', /已放弃本次行动/)
  await a.ask('/party leave', /已离开小队/)
  await a.ask('/cv operator engineer', /已选择干员 铁砧/)
  const first = a.lines.length
  await a.ask('/cv queue proving NORMAL', /已加入匹配/)
  await message(a, /行动 #\d+ · proving/, first)
  assert.notEqual(profile(a).activeRaid, previous)
  assert.equal(profile(again).activeRaid, previous)
  const oldSquad = await again.page('/cv operator', '行动终端')
  const previousRows = oldSquad.body.flatMap(row => (row.contents.text ?? row.contents).split('\n'))
  assert.deepEqual(previousRows.filter(row => row.includes(a.username)), ['阵亡 ' + a.username])
  const newSquad = await a.page('/cv', '行动终端')
  assert(!JSON.stringify(newSquad.body).includes(again.username), 'old teammate leaked into the new raid')
  assert(JSON.stringify(oldSquad.body).includes(again.username))
  await a.ask('/cv skill', /技能冷却中/)
  assert.equal(a.glass.length, 0, 'changing operator must not bypass a previous cooldown')
  console.log('PASS concurrent raids and shared cooldown after switching operator')
}

// Practice has a three-second walk-up exit, leaving time to observe a live rush on both sides of a transfer.
function rushing (bot) {
  return Object.values(bot.entity.attributes || {}).some(attr => attr.modifiers.some(m =>
    JSON.stringify(m).includes('craftov:vitals') && Math.abs(m.amount - 0.35) < 0.0001))
}

async function lifecycleTest () {
  const first = await login('r')
  await first.ask('/cv queue proving NORMAL', /已加入匹配/)
  await message(first, /行动 #\d+ · proving/)
  const raid = profile(first).activeRaid
  assert(raid)
  await first.ask('/cv skill', /技能 · 掠步/)
  await wait(() => rushing(first), 'rush modifier on first connection', 2500)
  first.loggingOut = true
  first.quit()
  await wait(() => first.ended, 'disconnect during rush')
  const back = await login('r')
  await message(back, /行动 #\d+ · proving/)
  assert.equal(profile(back).activeRaid, raid)
  await wait(() => rushing(back), 'remaining rush after reconnect', 2500)
  await back.ask('/cv skill', /技能冷却中/)
  const mark = back.lines.length
  const pos = back.entity.position
  await back.look(Math.atan2(pos.x - 8.5, pos.z - 8.5), 0, true)
  back.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(back.entity.position.x - 8.5, back.entity.position.z - 8.5) < 1.15, 'enter exit', 3000)
  } finally { back.clearControlStates() }
  assert(rushing(back), 'expected rush while extracting')
  await message(back, /撤离成功/, mark)
  await back.ask('/cv status', /^大厅$/)
  assert(!rushing(back), 'rush modifier carried to lobby')
  const saved = profile(back)
  assert(!saved.activeRaid && !saved.deployment)
  assert.equal(saved.stats.extracts, 1)
  console.log('PASS reconnect during rush, extraction clears movement modifier and settles once')
  await back.ask('/cv operator medic', /已选择干员 白鸮/)
  const next = back.lines.length
  await back.ask('/cv queue proving NORMAL', /已加入匹配/)
  await message(back, /行动 #\d+ · proving/, next)
  assert.notEqual(profile(back).activeRaid, raid)
  assert(!rushing(back))
  await back.ask('/cv skill', /技能冷却中/)
  assert.equal(profile(back).operator, 'medic')
  console.log('PASS second raid keeps only the cooldown, not the speed modifier')
}

async function run () {
  await start()
  if (lifecycle) await lifecycleTest()
  else await exercise()
  stopping = true
  for (const bot of clients) if (!bot.ended) bot.quit()
  await wait(() => clients.every(bot => bot.ended), 'logout')
  child.stdin.end('stop\n')
  await wait(() => closed, 'clean shutdown', 30000)
  assert.equal(child.exitCode, 0)
  assert(!/\bERROR\b/.test(log), log)
  for (const bot of clients) {
    const data = profile(bot)
    assert(!data.activeRaid && !data.deployment)
    assert.equal(data.operator, { a: 'engineer', b: 'recon', c: 'engineer', d: 'vanguard', r: 'medic' }[bot.username.at(-1)])
    assert(!data.cooldownUntil && !data.sprintUntil)
  }
  console.log('PASS shutdown voids the raid and retains only operator selection')
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, clients.map(bot => [bot.username, bot.entity?.position, bot.lines.slice(-12)]), log)
}).finally(async () => {
  stopping = true
  for (const bot of clients) if (!bot.ended) bot.quit()
  if (child && !closed) {
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
