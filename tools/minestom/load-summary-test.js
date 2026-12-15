// Real inventory packets, one offline client and synthetic records on this worktree's own loopback host.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { randomBytes, randomUUID } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const port = 26423
const packed = process.argv[2] === '--pack'
assert.deepEqual(process.argv.slice(2), packed ? ['--pack'] : [])
const modelPack = require('./model-pack')(port)
const { text } = modelPack
const host = '127.0.0.1'
const name = 'Load' + randomBytes(5).toString('hex')
const uuid = nameToMcOfflineUUID(name)
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const lines = []
let cwd, child, closed, bot, failure, log = ''

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

async function wait (check, description, timeout = 15000) {
  const until = Date.now() + timeout
  for (;;) {
    if (failure) throw failure
    if (child.exitCode !== null || child.signalCode) throw Error('Unexpected server exit')
    const result = check()
    if (result) return result
    if (Date.now() >= until) throw Error(`Timeout waiting for ${description}`)
    await sleep(40)
  }
}

async function command (cmd, expected) {
  const from = lines.length
  bot.chat('/cv ' + cmd)
  await wait(() => lines.slice(from).some(line => line.includes(expected)), expected)
}

function page (previous) {
  const current = bot.currentWindow
  return current && current !== previous && current.slots[49]?.customLore?.length && current
}

function checkSummary (window, raid, moved = false) {
  const button = window.slots[49]
  assert.equal(text(button.customName), raid ? '行动背包' : '仓库总价值 ◈880,000')
  assert.equal(button.componentMap.get('item_model').data, packed ? 'craftov:ui/icon_stash' : 'minecraft:chest')
  const amount = moved ? '146,000' : '146,600'
  assert.deepEqual(button.customLore.map(text), [
    `负重 ${moved ? '4.35' : '5.55'} kg · 轻装`, '舒适 32 kg · 超载 50 kg',
    `携带价值 ◈${amount} · 不含安全箱`, `战备值 ◈${amount}`,
    `安全箱内 ◈${moved ? '2,400' : '1,800'}`,
    ...(raid ? ['随身已投保 2 件'] : ['出发时可投保', '点击下方入库 · Shift 存同类', '右键打开商人'])
  ])
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  assert.deepEqual(listener(), [])
  cwd = fs.mkdtempSync(path.join(root, 'build/load-summary-'))
  const dir = path.join(cwd, 'minestom-data/players')
  fs.mkdirSync(dir, { recursive: true })
  const file = path.join(dir, uuid + '.json')
  const read = () => JSON.parse(fs.readFileSync(file, 'utf8'))
  const loadout = {
    3: { id: 'screws', amount: 2 }, 4: { id: 'key_dorm', amount: 1, dura: 1, uid: randomUUID() },
    18: { id: 'rig_1', amount: 1, uid: randomUUID(), contents: [{ id: 'gold_bar', amount: 2 }] },
    36: { id: 'pack_1', amount: 1, uid: randomUUID() }
  }
  const secure = [{ id: 'circuit', amount: 1 }]
  fs.writeFileSync(file, JSON.stringify({ uuid, name, level: 10, money: 150000, receivedStarter: true,
    loadout, secure, autoInsure: true, stash: [{ id: 'lion_statue', amount: 1 }] }), { flag: 'wx' })
  child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    ...(packed ? modelPack.env : {}),
    JAVA_OPTS: '-Djava.awt.headless=true', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '1'
  } })
  closed = new Promise(resolve => child.once('close', resolve))
  child.on('error', error => { failure = error })
  child.stdin.on('error', error => { failure = error })
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', data => { log += data })
  await wait(() => log.includes(`127.0.0.1:${port} maps=`), 'server ready', 45000)
  assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
  bot = mineflayer.createBot({ host, port, username: name, auth: 'offline', version: '1.21.11', viewDistance: 'tiny', logErrors: false })
  const ready = packed ? modelPack.attach(bot) : null
  bot.on('error', error => { failure = error })
  bot.on('kicked', reason => { failure = Error(JSON.stringify(reason)) })
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') lines.push(line) })
  await wait(() => lines.some(line => line.includes('独立测试档案')), 'login')
  assert.equal(bot._client.uuid, uuid)
  if (ready) await wait(ready, 'simulated pack receipt')
  console.log(packed ? 'Simulated pack receipt' : 'Vanilla without pack')
  bot.chat('/cv stash')
  const stash = await wait(() => page(), 'stash')
  checkSummary(stash, false)
  await bot.clickWindow(49, 1, 0)
  await wait(() => bot.currentWindow && bot.currentWindow !== stash && text(bot.currentWindow.title).includes('商人'), 'trader shortcut')
  bot.closeWindow(bot.currentWindow)
  await command('quote NORMAL', '战备值 ◈146600')
  assert.deepEqual(read().loadout, loadout)
  assert.deepEqual(read().secure, secure)
  assert.equal(read().money, 150000)
  console.log('PASS unmodified stash, nested contents, quote and trader shortcut')

  await command('queue proving NORMAL', '· proving · 小队 1')
  const before = read()
  assert(before.deployment.premium > 0)
  bot.chat('/cv bag')
  const bag = await wait(() => page(), 'raid bag')
  checkSummary(bag, true)
  await bot.clickWindow(3, 0, 0)
  const updated = await wait(() => page(bag), 'secure transfer')
  checkSummary(updated, true, true)
  assert.equal(updated.slots[3], null)
  assert.deepEqual(read().deployment, before.deployment)
  assert.equal(read().money, before.money)
  console.log('PASS insured bag, live weight and secure appraisal after transfer, unchanged deployment')
  bot.closeWindow(updated)
  await command('leave confirm', '已放弃本次行动')
  await wait(() => !read().activeRaid, 'settlement')
  assert.deepEqual(read().secure, [...secure, loadout[3]])
  console.log('PASS protected contents persisted exactly once')
}

for (const signal of ['SIGTERM', 'SIGINT']) process.on(signal, () => { failure = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, lines.slice(-5), log.slice(-1000))
}).finally(async () => {
  bot?.quit()
  if (child) {
    const kill = setTimeout(() => { if (child.pid && child.exitCode === null && !child.signalCode) child.kill('SIGKILL') }, 20000)
    if (child.stdin.writable) child.stdin.end('stop\n')
    await closed
    clearTimeout(kill)
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
  if (!process.exitCode) {
    assert.equal(child.exitCode, 0)
    assert.deepEqual(listener(), [])
    assert(!log.includes(' ERROR '), log.slice(-1000))
    if (failure) throw failure
  }
})
