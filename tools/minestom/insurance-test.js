// Only fresh accounts on a standalone test process with exported map templates.
const assert = require('node:assert/strict')
const { spawn } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const { createRequire } = require('node:module')
const { setTimeout: sleep } = require('node:timers/promises')
const fs = require('node:fs')
const path = require('node:path')
const root = path.resolve(__dirname, '../..')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const eligible = require('./eligible')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const cwd = fs.mkdtempSync(path.join(root, 'build/fees-'))
const tag = 'Fee' + randomBytes(4).toString('hex')
const port = 26217
let server, log = '', ended = false
const players = []

async function wait (predicate, description, timeout = 15000) {
  const deadline = Date.now() + timeout
  for (;;) {
    const result = predicate()
    if (result) return result
    if (ended || Date.now() >= deadline) throw Error(description + '\n' + log.slice(-1700))
    await sleep(50)
  }
}

async function start () {
  log = ''
  ended = false
  server = spawn(launcher, [], { cwd, env: {
    LANG: 'en_US.UTF-8', PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd,
    CRAFTOV_AUTH: 'local', CRAFTOV_WAIT_SECONDS: '1', CRAFTOV_PORT: String(port),
    CRAFTOV_CONTENT: path.join(root, 'build/world-content')
  } })
  for (const stream of [server.stderr, server.stdout]) stream.on('data', bytes => { log += bytes.toString() })
  server.once('close', () => { ended = true })
  await wait(() => /^Done \(.*\)! Craftov .*127\.0\.0\.1:26217 maps=.*chiyuan/m.test(log), 'map server', 30000)
}

async function stop (crash) {
  if (!server || ended) return
  if (crash) server.kill('SIGKILL')
  else server.stdin.end('stop\n')
  await wait(() => ended, 'test server shutdown')
  if (!crash) assert.equal(server.exitCode, 0)
  players.splice(0)
}

async function join (letter) {
  const username = tag + letter
  const bot = mineflayer.createBot({ username, auth: 'offline', version: '1.21.11', host: '127.0.0.1', port, logErrors: false })
  players.push(bot)
  const lines = []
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

async function run () {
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
  if (server && !ended) await stop(false)
  if (ended) fs.rmSync(cwd, { recursive: true, force: true })
})
