// Run after :platform:minestom:installDist. The child and both accounts live under a fresh build directory.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const port = 26419
const pack = require('./model-pack')(port)
const prefix = 'rg' + randomBytes(4).toString('hex')
const clients = new Set()
let child, cwd, failure, closed
let log = ''

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

async function wait (check, what, timeout = 12000) {
  const end = Date.now() + timeout
  while (true) {
    if (failure) throw failure
    if (closed) throw Error('Unexpected server exit')
    const result = check()
    if (result) return result
    if (Date.now() > end) throw Error(`Timeout: ${what}`)
    await sleep(20)
  }
}

async function start () {
  assert.deepEqual(listener(), [])
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/rejoin-grace-'))
  fs.writeFileSync(path.join(cwd, 'game.yml'), 'tiers:\n  NORMAL:\n    entry-fee: 1000\n')
  child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    JAVA_OPTS: '-Djava.awt.headless=true', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), ...pack.env,
    CRAFTOV_CONTENT: 'content', CRAFTOV_GAME_CONFIG: 'game.yml', CRAFTOV_MAX_SQUADS: '2', CRAFTOV_WAIT_SECONDS: '2'
  } })
  child.once('close', () => { closed = true })
  child.on('error', error => { failure = error })
  child.stdin.on('error', error => { failure = error })
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', chunk => { log += chunk })
  await wait(() => log.includes(`127.0.0.1:${port} maps=[proving]`), 'isolated proving ground', 45000)
}

async function join (suffix) {
  assert.deepEqual(listener(), [`p${child.pid}`, `n127.0.0.1:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny' })
  clients.add(bot)
  const ready = pack.attach(bot)
  const lines = []
  bot.timers = 0
  bot._client.on('set_cooldown', packet => { if (packet.cooldownTicks > 0) bot.timers++ })
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') lines.push(line) })
  bot.once('end', () => clients.delete(bot))
  bot.on('error', error => { failure = error })
  bot.on('kicked', reason => { failure = Error(JSON.stringify(reason)) })
  bot.expect = (text, start = 0) => wait(() => lines.slice(start).find(s => s.includes(text)), `${username} ${text}`)
  bot.ask = (cmd, text) => {
    const start = lines.length
    bot.chat('/cv ' + cmd)
    return bot.expect(text, start)
  }
  await bot.expect('独立测试档案')
  await wait(ready, 'inventory projection')
  assert.match(bot._client.uuid, /^[a-f0-9-]{36}$/i)
  const file = path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')
  bot.profile = () => JSON.parse(fs.readFileSync(file, 'utf8'))
  bot.hp = async () => Number((await bot.ask('vitals', '生命 ')).match(/生命 (\d+)\/100/)[1])
  return bot
}

async function exchange (a, b, protectedSeat) {
  for (const [bot, other] of [[a, b], [b, a]]) {
    await wait(() => bot.entities[other.entity.id]?.uuid === other._client.uuid, 'current connection in same instance')
    await bot.lookAt(other.entity.position.offset(0, 1.3, 0), true)
  }
  await sleep(150)
  const timers = [a.timers, b.timers]
  for (const bot of [a, b]) bot.swingArm('right')
  await sleep(250)
  const hp = await Promise.all([a.hp(), b.hp()])
  assert.deepEqual([a.timers - timers[0], b.timers - timers[1]], [protectedSeat ? 0 : 1, 1])
  return hp
}

async function run () {
  await start()
  let a = await join('a')
  const b = await join('b')
  await a.ask('insurance on', '自动投保已开启')
  await Promise.all([a, b].map(p => p.ask('queue proving NORMAL', '行动 #')))
  const before = a.profile()
  assert(before.activeRaid && before.activeRaid === b.profile().activeRaid)
  assert.equal(before.deployment.entryFee, 1000)
  assert(before.deployment.premium > 0)
  await a.ask('skill', '技能 ·')
  for (let round = 0; round < 2; ++round) {
    a.quit()
    await wait(() => !clients.has(a) && Object.values(b.entities).some(e => e.name === 'mannequin'), 'detached seat')
    a = await join('a')
    await a.expect('行动 #')
    await a.ask('skill', '技能冷却中')
    assert.deepEqual(a.profile(), before)
    await sleep(700)
    assert.deepEqual(await exchange(a, b, true), [100, 100])
    console.log('PASS original raid, no new fee, preserved cooldown and blocked exchange', round + 1)
  }
  await sleep(1350)
  const hp = await exchange(a, b, false)
  assert(hp.every(n => n > 0 && n < 100), `both players resume after grace: ${hp}`)
  await Promise.all([a, b].map(p => p.ask('leave confirm', '已放弃本次行动')))
  for (const bot of [a, b]) {
    const saved = bot.profile()
    assert(!saved.activeRaid && !saved.deployment)
    assert.equal(saved.reports.length, 1)
  }
  console.log('PASS both directions resume and each seat settles once', hp)
}

async function stop () {
  for (const bot of clients) bot.quit()
  if (child && !closed) {
    child.stdin.end('stop\n')
    for (let i = 0; !closed && i < 600; ++i) await sleep(50)
    assert(closed && child.exitCode === 0, 'clean child shutdown')
  }
  assert(!log.includes(' ERROR '), log.slice(-2000))
  assert.deepEqual(listener(), [])
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
run().finally(stop).catch(error => {
  console.error(error, log.slice(-2000))
  process.exitCode = 1
})
