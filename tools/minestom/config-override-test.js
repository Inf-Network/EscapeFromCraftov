// Run after :platform:minestom:installDist and npm ci in tools/bot. Use only disposable hosts.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { createRequire } = require('node:module')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const host = '127.0.0.1', port = 26407
const runs = fs.mkdtempSync(path.join(root, 'build/config-test-'))
let interrupted

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

async function exercise (name, yaml, rejection) {
  assert.deepEqual(listener(), [], '26407 busy')
  const cwd = fs.mkdtempSync(path.join(runs, name + '-'))
  const env = { PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
    JAVA_OPTS: '-Djava.awt.headless=true', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port),
    CRAFTOV_WAIT_SECONDS: '1', CRAFTOV_CONTENT: path.join(root, 'build/world-content') }
  const file = path.join(cwd, 'game.yml')
  if (yaml !== undefined) env.CRAFTOV_GAME_CONFIG = 'game.yml'
  if (typeof yaml === 'string') fs.writeFileSync(file, yaml, { flag: 'wx' })
  const child = spawn(launcher, [], { cwd, env })
  let log = '', closed = false, failure, bot
  child.once('close', () => { closed = true })
  child.on('error', error => { failure = error })
  child.stdin.on('error', error => { failure = error })
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', text => { log += text })
  const ready = () => /^Done .*127\.0\.0\.1:26407 maps=/m.test(log)
  async function wait (check, what, timeout = 16000) {
    const until = Date.now() + timeout
    while (true) {
      if (failure || interrupted) throw failure || interrupted
      const ok = check()
      if (ok) return ok
      if (closed || Date.now() > until) throw Error(`${name}: ${what}\n${log.slice(-1800)}`)
      await sleep(35)
    }
  }
  try {
    await wait(() => ready() || closed, 'startup', 45000)
    if (rejection) {
      assert(closed && !ready(), 'invalid file started a host')
      assert.equal(child.signalCode, null)
      assert.notEqual(child.exitCode, 0)
      assert.match(log, /CRAFTOV_GAME_CONFIG/)
      assert.match(log, rejection)
      assert(!fs.existsSync(path.join(cwd, 'minestom-data')), 'invalid config reached the profile store')
      assert.equal(fs.existsSync(file), yaml !== null)
      console.log('PASS rejected before startup and profile access', name)
      return
    }
    assert(ready(), log)
    assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
    if (yaml) {
      assert.equal(fs.readFileSync(file, 'utf8'), yaml)
      // The overlay must not be reopened by lazy gameplay classes after startup.
      fs.writeFileSync(file, 'insurance: {rate: 2}\n')
    }
    const username = 'Cfg' + randomBytes(5).toString('hex')
    bot = mineflayer.createBot({ host, port, username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny', logErrors: false })
    const lines = []
    bot.on('messagestr', (line, type) => { if (type !== 'game_info') lines.push(line) })
    bot.on('error', error => { failure = error })
    bot.on('kicked', reason => { failure = Error(JSON.stringify(reason)) })
    const ask = async (cmd, text) => {
      const from = lines.length
      bot.chat('/cv ' + cmd)
      return wait(() => lines.slice(from).find(line => line.includes(text)), text)
    }
    await wait(() => lines.some(l => l.includes('独立测试档案')), 'own player')
    assert.match(bot._client.uuid, /^[a-f0-9-]{36}$/i)
    const profile = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')))
    const cash = profile().money
    assert.equal(cash, 150000)
    await ask('insurance on', '自动投保已开启')
    const quote = await ask('quote NORMAL', '保险费 ◈')
    const premium = Number(quote.match(/保险费 ◈(\d+)/)[1])
    const entry = Number(quote.match(/入场费 ◈(\d+)/)[1])
    assert.equal(entry, yaml ? 4321 : 0)
    if (yaml) assert.equal(premium, 0)
    else assert(premium > 0)
    assert.match(await ask('quote SECRET', '要求 ◈250000'), /入场费 ◈43000/)
    await ask('queue proving NORMAL', '行动 #')
    const saved = profile()
    assert(saved.activeRaid)
    assert.equal(saved.deployment.entryFee, entry)
    assert.equal(saved.deployment.premium, premium)
    assert.equal(saved.money, cash - premium - entry)
    console.log('PASS quotation and actual debit', name, { premium, entry, balance: saved.money })
  } finally {
    if (bot) bot.quit()
    if (!closed) {
      if (ready()) child.stdin.end('stop\n')
      else if (child.pid) child.kill('SIGKILL')
      for (let i = 0; i < 300 && !closed; i++) await sleep(100)
      if (!closed) {
        child.kill('SIGKILL')
        await new Promise(resolve => child.once('close', resolve))
        throw Error('shutdown timeout')
      }
    }
    assert.deepEqual(listener(), [])
    if (!rejection) {
      assert.equal(child.exitCode, 0, log)
      assert.doesNotMatch(log, /\bERROR\b|Exception/)
    }
  }
}

async function run () {
  fs.accessSync(launcher, fs.constants.X_OK)
  fs.accessSync(path.join(root, 'build/world-content/maps/proving.yml'))
  await exercise('missing', null, /game\.yml/)
  await exercise('invalid', 'tutorial: {reward: 1.5}\n', /tutorial\.reward/)
  await exercise('unknown', 'insurance: {rat: 0}\n', /insurance\.rat/)
  await exercise('duplicate', 'training: {enabled: true, enabled: false}\n', /training\.enabled/)
  await exercise('step-up', 'slide: {step-up: 1.00000000000000001}\n', /slide\.step-up/)
  await exercise('max-drop', 'slide: {max-drop: 2147483647}\n', /slide\.max-drop/)
  await exercise('zero-bounty', 'bounty: {step: 0}\n', /bounty\.step/)
  await exercise('default')
  await exercise('override', `insurance: {rate: 0, rarity-rate: {GOLD: 0, RED: 0}}
tiers: {NORMAL: {entry-fee: 4321}}
slide: {step-up: 1, max-drop: 3}
bounty: {step: 1}
`)
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  console.error(error)
  process.exitCode = 1
}).finally(() => fs.rmSync(runs, { recursive: true, force: true }))
