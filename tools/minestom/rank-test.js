// node tools/minestom/rank-test.js [--fill | --smoke [--exported]] after :platform:minestom:installDist.
// Only use the loopback child started here. Seed ranked accounts before the first boot.
const assert = require('node:assert/strict')
const { spawn } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const os = require('node:os')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const fill = process.argv.includes('--fill')
const port = Number(process.env.PORT || (fill ? 26240 : 26214))
assert([26214, 26223, 26240].includes(port))
const prefix = 'rank' + randomBytes(4).toString('hex')
const clients = new Set()
const smoke = process.argv.includes('--smoke')
const exported = smoke && process.argv.includes('--exported')
let cwd, server, interrupted

async function wait (check, what, timeout = 16000) {
  const until = Date.now() + timeout
  while (true) {
    if (interrupted) throw interrupted
    if (server.error) throw server.error
    if (!server.stopping && server.closed) throw Error('unexpected server exit')
    const value = check()
    if (value) return value
    if (Date.now() > until) throw Error(`timeout: ${what}`)
    await sleep(35)
  }
}

async function start () {
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '5',
    CRAFTOV_CONTENT: exported ? path.join(root, 'build/world-content') : 'content'
  } })
  const run = { child, log: '', stdout: '' }
  server = run
  child.once('close', () => { run.closed = true })
  child.on('error', error => { run.error = error })
  child.stdin.on('error', error => { run.error = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', data => {
      run.log = (run.log + data).slice(-5000)
      if (stream === child.stdout) run.stdout += data
    })
  }
  await wait(() => run.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`)), 'own server', 45000)
}

async function stop (crash = false) {
  server.stopping = true
  const child = server.child
  if (crash) assert(child.kill('SIGKILL'))
  else child.stdin.write('stop\n')
  await wait(() => server.closed && !clients.size, 'shutdown', 30000)
  if (crash) assert.equal(child.signalCode, 'SIGKILL')
  else assert.equal(child.exitCode, 0)
}

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(prefix + suffix) + '.json')
}

function seed (suffix) {
  const name = prefix + suffix
  // A random extraction objective must not change this fixture's XP and level reward.
  const now = new Date()
  const taskDay = Math.floor(Date.UTC(now.getFullYear(), now.getMonth(), now.getDate(), now.getHours() - 4) / 86400000)
  const tasks = ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 10 }))
  fs.writeFileSync(file(suffix), JSON.stringify({
    name, taskDay, tasks, uuid: nameToMcOfflineUUID(name), receivedStarter: true, level: 3,
    xp: suffix === 'a' ? Math.round(800 * 3 ** 1.25) - 1 : 0, rankPoints: 1000, money: 75000,
    loadout: { 3: { id: 'gold_bar', amount: 1 } }
  }), { flag: 'wx' })
}

async function login (suffix) {
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  bot.lines = []
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.once('end', () => clients.delete(bot))
  bot.on('error', error => { bot.failure = error })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  bot.expect = (text, from = 0) => wait(() => {
    if (bot.failure) throw bot.failure
    assert(clients.has(bot), `disconnected: ${username}`)
    return bot.lines.slice(from).find(line => line.includes(text))
  }, `${username} ${text}`)
  bot.ask = (cmd, text) => {
    const from = bot.lines.length
    bot.chat('/cv ' + cmd)
    return bot.expect(text, from)
  }
  bot.profile = () => JSON.parse(fs.readFileSync(file(suffix), 'utf8'))
  await bot.expect('独立测试档案')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

const ranked = 'queue proving NORMAL ranked'
async function fillTest () {
  const a = await login('a')
  const b = await login('b')
  let c = await login('c')
  const d = await login('d')
  const duo = 'queue proving NORMAL trio ranked fill'
  const single = 'queue proving NORMAL trio false true'
  await a.ask(`party invite ${b.username}`, '已发出邀请')
  await b.ask('party accept', '已加入小队')
  await a.ask('queue proving NORMAL solo', '单人行动需要先离开小队')
  await c.ask(duo, '排位赛需要账号等级 3')
  await a.ask(duo, '自动补位')
  await c.ask(single, '自动补位')
  await b.ask('cancel', '已取消匹配')
  await c.ask('status', '匹配中')
  await c.ask('cancel', '已取消匹配')
  console.log('PASS solo refusal, independent eligibility and cancellation by duo member')
  await a.ask(duo, '自动补位')
  await c.ask(single, '自动补位')
  await d.ask('queue proving NORMAL solo casual', '已加入匹配')
  const location = line => line.match(/行动 #\d+ · proving · 小队 \d+/)[0]
  const positions = await Promise.all([a, b, c, d].map(async p => location(await p.expect('行动 #'))))
  assert.equal(positions[0], positions[1])
  assert.equal(positions[0], positions[2])
  assert.notEqual(positions[0], positions[3])
  const key = a.profile().activeRaid
  assert(key && [b, c, d].every(p => p.profile().activeRaid === key))
  c.quit()
  await wait(() => !clients.has(c), 'disconnect')
  await sleep(300)
  c = await login('c')
  assert.equal(location(await c.expect('行动 #')), positions[0])
  const marker = 'hello' + prefix
  c.chat(marker)
  await Promise.all([a, b].map(p => p.expect(marker)))
  const late = await login('e')
  await late.ask(single, '行动 #')
  assert(late.profile().activeRaid && late.profile().activeRaid !== key)
  assert(!d.lines.some(line => line.includes(marker)))
  console.log('PASS filled party reconnect, team chat isolation, solo enemy and separate late raid')
  for (const p of [a, b, c, d]) {
    await p.ask('leave confirm', '行动结算')
    const saved = p.profile()
    assert.equal(saved.reports.length, 1)
    assert.equal(saved.reports[0].rankDelta, p === a || p === b ? -12 : 0)
    assert.equal(saved.reports[0].tier.includes('排位'), p === a || p === b)
  }
  console.log('PASS ranked duo and unranked fill settled once at their own rates')
  await stop()
}

async function rankTest () {
  let a = await login('a')
  const b = await login('b')
  const c = await login('c')
  await c.ask('rank', '排位需 Lv.3')
  await c.ask('report', '暂无这场战报')
  await c.ask('report 21', '用法')
  await c.ask(ranked, '排位赛需要账号等级 3')
  await a.ask(`party invite ${c.username}`, '已发出邀请')
  await c.ask('party accept', '已加入小队')
  assert((await a.ask(ranked, '排位赛需要账号等级 3')).includes(c.username))
  await a.ask('status', '大厅')
  await c.ask('party leave', '离开')
  await a.ask(`party invite ${b.username}`, '已发出邀请')
  await b.ask('party accept', '已加入小队')
  console.log('PASS newcomer and mixed-level party rejected before queueing')

  await a.ask(ranked, '已加入匹配')
  await c.ask('queue proving NORMAL', '已加入匹配')
  await Promise.all([a, b, c].map(p => p.expect('行动 #')))
  const key = a.profile().activeRaid
  assert(key && b.profile().activeRaid === key && c.profile().activeRaid === key)
  assert.equal(a.profile().reports.length, 0)
  a.quit()
  await wait(() => !clients.has(a), 'disconnect')
  await sleep(300)
  a = await login('a')
  await a.expect('行动 #')
  assert.equal(a.profile().activeRaid, key)
  for (const p of [b, c]) {
    p.chat('/cv leave confirm')
    p.chat('/cv leave confirm')
    await p.expect('行动结算')
    const saved = p.profile()
    assert.equal(saved.reports.length, 1)
    assert.equal(saved.stats.deaths, 1)
    assert.equal(saved.xp, 40)
    assert.equal(saved.reports[0].rankDelta, p === b ? -12 : 0)
    assert.equal(saved.rankPoints, p === b ? 988 : 1000)
    assert.equal(saved.reports[0].tier.includes('排位'), p === b)
  }
  assert.equal(a.profile().activeRaid, key)
  const { x, z } = a.entity.position
  await a.look(Math.atan2(x - 8.5, z - 8.5), 0, true)
  a.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(a.entity.position.x - 8.5, a.entity.position.z - 8.5) < 1.2, 'reach exit')
  } finally { a.clearControlStates() }
  await a.expect('撤离成功')
  await a.expect('行动结算')
  await a.expect('升级奖励 ◈20000')
  await a.ask('rank', '账号 Lv.4')
  const latest = await a.ask('report', '战报 #1')
  assert(latest.includes('常规 · 排位'))
  const win = a.profile()
  assert.equal(win.reports.length, 1)
  assert.equal(win.reports[0].xp, 150)
  assert.equal(win.rankPoints, 1000)
  assert.equal(win.xp, 149)
  assert.equal(win.seasonXp, 150)
  assert.equal(win.money, 95000)
  assert.equal(win.stats.extracts, 1)
  console.log('PASS shared pool, independent outcomes, duplicate leave, reconnect and level reward')

  // A fresh ranked solo times out offline. Unlike surrender, missing earns no XP.
  const d = await login('d')
  await d.ask(ranked, '行动 #')
  const beforeTimeout = d.profile()
  d.quit()
  await wait(() => !clients.has(d) && d.profile().activeRaid == null, 'ranked reconnect deadline')
  const lost = d.profile()
  assert.equal(lost.rankPoints, 988)
  assert.equal(lost.xp, beforeTimeout.xp)
  assert.equal(lost.reports.length, 1)
  assert.equal(lost.reports[0].lostValue, 68000)
  assert.match(lost.reports[0].outcome, /失踪/)
  const returned = await login('d')
  await returned.ask('report', '失踪')
  assert.deepEqual(returned.profile().reports, lost.reports)
  console.log('PASS offline timeout, rank loss and no XP or duplicate report')
  await stop()
  for (const crash of [false, true]) {
    await start()
    a = await login('a')
    await a.ask('report 1', '战报 #1')
    const before = a.profile()
    assert.deepEqual(before.reports, win.reports)
    await a.ask(ranked, '行动 #')
    assert(a.profile().activeRaid)
    await stop(crash)
    await start()
    a = await login('a')
    const after = a.profile()
    for (const field of ['level', 'xp', 'money', 'seasonXp', 'rankPoints', 'reports', 'stats', 'loadout', 'secure']) {
      assert.deepEqual(after[field], before[field], `voided ${field}`)
    }
    assert.equal(after.activeRaid ?? null, null)
    assert.equal(after.deployment ?? null, null)
    assert.equal(after.mail.length, before.mail.length + 1)
    assert.equal(after.mail.at(-1).money, 5000)
    await a.ask('report 2', '暂无这场战报')
    await stop()
    console.log('PASS ranked void without progress or extra report:', crash ? 'SIGKILL' : 'stop')
  }
}

async function run () {
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'craftov-rank-'))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  if (!smoke) { seed('a'); seed('b'); seed('d') }
  await start()
  if (fill) return fillTest()
  if (!smoke) return rankTest()
  const args = [path.join(__dirname, 'smoke.js')]
  if (exported) args.push('--exported')
  const client = spawn(process.execPath, args, { cwd, stdio: 'inherit', env: { ...process.env, PORT: String(port), SERVER_DIR: cwd } })
  const code = await new Promise((resolve, reject) => {
    client.once('error', reject)
    client.once('close', resolve)
  })
  assert.equal(code, 0, 'smoke')
  await stop()
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => bot.lines.slice(-7)), server?.log)
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
