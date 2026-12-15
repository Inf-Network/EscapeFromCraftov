// Only fresh accounts on a standalone test process with exported map templates.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const { createRequire } = require('node:module')
const { setTimeout: sleep } = require('node:timers/promises')
const fs = require('node:fs')
const path = require('node:path')
const root = path.resolve(__dirname, '../..')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const eligible = require('./eligible')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
const notices = process.argv[2] === '--notice'
assert(notices ? process.argv.length === 3 : process.argv.length === 2)
const cwd = fs.mkdtempSync(path.join(root, 'build/fees-'))
const tag = 'Fee' + randomBytes(4).toString('hex')
const port = notices ? 26940 : 26217
const config = path.join(cwd, 'insurance.yml')
function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (![0, 1].includes(result.status) || result.stderr) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}
let server, log = '', ended = false, interrupted
for (const sig of ['SIGINT', 'SIGTERM']) process.on(sig, () => { interrupted = Error(sig) })
const players = []

async function wait (predicate, description, timeout = 15000) {
  const deadline = Date.now() + timeout
  for (;;) {
    if (interrupted) throw interrupted
    const result = predicate()
    if (result) return result
    if (ended || Date.now() >= deadline) throw Error(description + '\n' + log.slice(-1700))
    await sleep(50)
  }
}

async function start (loss = 0, minutes = 0) {
  assert.deepEqual(listener(), [], 'Test port busy')
  if (notices) fs.writeFileSync(config, `insurance:
  rate: 0.075
  rarity-rate: { GOLD: 0.11, RED: 0.195 }
  loss-chance: ${loss}
  return-minutes: ${minutes}
`)
  log = ''
  ended = false
  server = spawn(launcher, [], { cwd, env: {
    LANG: 'en_US.UTF-8', PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, JAVA_OPTS: '-Djava.awt.headless=true',
    ...(notices ? { CRAFTOV_GAME_CONFIG: config } : {}),
    CRAFTOV_AUTH: 'local', CRAFTOV_WAIT_SECONDS: '1', CRAFTOV_PORT: String(port),
    CRAFTOV_CONTENT: path.join(root, 'build/world-content')
  } })
  for (const stream of [server.stderr, server.stdout]) stream.on('data', bytes => { log += bytes.toString() })
  server.once('error', error => { interrupted = error })
  server.stdin.on('error', error => { interrupted = error })
  server.once('close', () => { ended = true })
  await wait(() => log.includes(`127.0.0.1:${port} maps=`) && log.includes('chiyuan'), 'map server', 30000)
}

async function stop (crash) {
  if (!server || ended) return
  if (crash) server.kill('SIGKILL')
  else server.stdin.end('stop\n')
  await wait(() => ended, 'test server shutdown')
  if (crash) assert.equal(server.signalCode, 'SIGKILL')
  else assert.equal(server.exitCode, 0)
  players.splice(0)
}

async function join (letter) {
  assert.deepEqual(listener(), [`p${server.pid}`, `n127.0.0.1:${port}`])
  const username = tag + letter
  const bot = mineflayer.createBot({ username, auth: 'offline', version: '1.21.11', host: '127.0.0.1', port, logErrors: false })
  players.push(bot)
  const lines = []
  bot.results = () => lines.filter(line => line.includes('保险理赔 ·'))
  if (notices) {
    bot.dialogs = []
    bot._client.on('show_dialog', packet => bot.dialogs.push(JSON.stringify(packet.dialog.data)))
  }
  bot.on('messagestr', m => lines.push(m))
  bot.on('error', e => { bot.failure = e })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  bot.ask = (cmd, match) => {
    const from = cmd ? lines.length : 0
    if (cmd) bot.chat('/cv ' + cmd)
    return wait(() => {
      if (bot.failure) throw bot.failure
      return lines.slice(from).find(m => match.test(m))
    }, username + ' ' + match)
  }
  await bot.ask('', /独立测试档案/)
  bot.read = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json'), 'utf8'))
  return bot
}

async function noticeTest () {
  // One insured record per account. A teammate keeps the loss pending until the last seat leaves.
  for (const suffix of 'ABCDE') {
    const file = eligible(cwd, tag + suffix)
    const p = JSON.parse(fs.readFileSync(file))
    assert(p.loadout[36])
    p.loadout = { 36: p.loadout[36] }
    p.tutorialDone = p.briefed = p.autoInsure = true
    fs.writeFileSync(file, JSON.stringify(p))
  }
  await start(0, 7)
  let a = await join('A')
  const b = await join('B')
  await a.ask('quote', /普通 7.5% · 金色 11% · 红色 19.5%/)
  await a.ask('', /找回率 100%/)
  await a.ask('', /关局后 7 分钟/)
  a.chat('/cv deploy')
  const page = await wait(() => a.dialogs.find(d => d.includes('预计保费')), 'insurance tooltip')
  for (const text of ['7.5%', '11%', '19.5%', '找回率 100%', '7 分钟']) assert(page.includes(text), text)
  console.log('PASS configured rates, recovery and delay in quote and deployment dialog')
  async function duo (owner, mate) {
    await owner.ask('party invite ' + mate.username, /已发出邀请/)
    await mate.ask('party accept', /已加入小队/)
    await owner.ask('queue proving NORMAL', /行动 #/)
    await mate.ask('', /行动 #/)
    assert.equal(owner.read().activeRaid, mate.read().activeRaid)
    assert(owner.read().deployment.premium > 0)
    await owner.ask('leave confirm', /已放弃/)
    await wait(() => owner.read().insuranceResults?.length, 'pending loss')
    await sleep(1200)
    assert.equal(owner.read().insuranceResults[0].returned, -1)
    assert.equal(owner.results().length, 0)
  }
  async function notice (bot, found) {
    await bot.ask('', new RegExp(`保险理赔 · 试验场 · 找回 ${found} 件，未找回 ${1 - found} 件`))
    await wait(() => bot.read().insuranceResults[0].announced, 'acknowledged result')
    assert.equal(bot.results().length, 1)
  }
  await duo(a, b)
  a.quit()
  await b.ask('leave confirm', /已放弃/)
  await notice(b, 1)
  a = await join('A')
  await notice(a, 1)
  assert.equal(a.read().claims.length, 1)
  assert(!a.read().claims[0].waitingFor)
  await stop(false)
  await start(1)
  a = await join('A')
  await a.ask('status', /大厅/)
  assert.equal(a.results().length, 0)
  await a.ask('insurance', /保险理赔 · 试验场 · 找回 1 件/)
  assert.equal(a.read().claims.length, 1)
  console.log('PASS delayed result after closure, offline owner, durable acknowledgement and manual lookup')
  const c = await join('C')
  await c.ask('queue proving NORMAL', /行动 #/)
  await c.ask('leave confirm', /已放弃/)
  await notice(c, 0)
  assert.equal(c.read().claims.length, 0)
  assert.equal(c.read().mailbox.length, 0)
  await stop(false)
  await start()
  let d = await join('D'), e = await join('E')
  const before = e.read()
  await duo(d, e)
  await stop(true)
  await start()
  d = await join('D')
  e = await join('E')
  await notice(d, 1)
  await wait(() => d.read().mailbox.length === 1, 'immediate claim after interrupted raid')
  assert.equal(d.read().claims.length, 0)
  assert.equal(e.read().money, before.money)
  assert.deepEqual(e.read().loadout, before.loadout)
  assert.equal(e.read().claims.length, 0)
  assert.equal(e.read().insuranceResults.length, 0)
  assert.equal(e.results().length, 0)
  await stop(false)
  await start()
  for (const suffix of 'CDE') {
    const bot = await join(suffix)
    await bot.ask('status', /大厅/)
    assert.equal(bot.results().length, 0)
    assert.equal(bot.read().mailbox.length, suffix === 'D' ? 1 : 0)
  }
  console.log('PASS all lost, interrupted close, no double notification or payment, active seat voided')
}

async function run () {
  if (notices) return noticeTest()
  eligible(cwd, tag + 'A')
  eligible(cwd, tag + 'B', 43000)
  eligible(cwd, tag + 'C', 42999)
  await start()
  let a = await join('A')
  const low = await join('D')
  await low.ask('queue chiyuan SECRET', /战备值/)
  const c = await join('C')
  await c.ask('queue chiyuan SECRET', /余额不足/)
  assert.equal(c.read().money, 42999)
  assert.equal(c.read().deployment ?? null, null)
  console.log('PASS insufficient readiness and cash leave the account unchanged')

  const b = await join('B')
  await b.ask('insurance on', /自动投保已开启/)
  await b.ask('queue chiyuan SECRET', /本局装备未投保/)
  await b.ask('', /行动 #/)
  assert.equal(b.read().money, 0)
  assert.equal(b.read().deployment.premium, 0)
  await b.ask('leave confirm', /已放弃/)
  assert.equal(b.read().claims.length, 0)
  assert.equal(b.read().insuranceResults.length, 0)
  console.log('PASS exactly enough cash for admission, optional premium skipped')

  await a.ask('insurance on', /自动投保已开启/)
  const line = await a.ask('quote SECRET', /要求 ◈250000/)
  const premium = Number(line.match(/保险费 ◈(\d+)/)[1])
  assert(premium > 0)
  const original = a.read()
  for (const crash of [false, true]) {
    const before = a.read()
    await a.ask('queue chiyuan SECRET', /行动 #/)
    const saved = a.read()
    assert.equal(saved.deployment.premium, premium)
    assert.equal(saved.deployment.entryFee, 43000)
    assert.equal(saved.money, original.money - 43000 - premium)
    assert.equal(saved.deployment.loadout['36'].insured ?? null, null)
    await stop(crash)
    await start()
    a = await join('A')
    const after = a.read()
    assert.equal(after.money, original.money)
    assert.deepEqual(after.loadout, original.loadout)
    assert.deepEqual(after.secure, original.secure)
    assert.equal(after.claims.length, 0)
    assert.equal(after.insuranceResults.length, 0)
    assert.equal(after.mail.length, before.mail.length + 1)
    assert.equal(after.mail.at(-1).money, 5000)
    console.log('PASS', crash ? 'crash' : 'stop', 'both charges refunded once, no claim', { premium })
  }
  await a.ask('queue chiyuan SECRET', /行动 #/)
  await a.ask('leave confirm', /已放弃/)
  const lost = a.read()
  assert.equal(lost.money, original.money - 43000 - premium)
  assert(lost.claims.every(c => c.readyAt > Date.now() && !c.item.contents && !c.item.insured))
  await stop(false)
  await start()
  a = await join('A')
  assert.equal(a.read().money, lost.money)
  assert.equal(a.read().claims.length, lost.claims.length)
  assert.deepEqual(a.read().mail, lost.mail)
  console.log('PASS settled loss and pending returns survive restart', { returns: lost.claims.length })
}
run().catch(error => { console.error(error); process.exitCode = 1 }).finally(async () => {
  for (const bot of players) bot.quit()
  if (server?.pid && !ended) {
    if (!server.stdin.writableEnded) server.stdin.end('stop\n')
    for (let i = 0; !ended && i < 150; i++) await sleep(100)
    if (!ended) {
      server.kill('SIGKILL')
      await new Promise(resolve => server.once('close', resolve))
    }
  }
  if (!server || ended) fs.rmSync(cwd, { recursive: true, force: true })
})
