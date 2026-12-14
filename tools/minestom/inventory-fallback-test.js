// Check inventory model projection across independent pack sessions on a private server.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { randomBytes, createHash } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const port = 26409
const prefix = 'if' + randomBytes(4).toString('hex')
const clients = new Set()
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

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

const zip = path.join(root, 'build/minestom/pack/craftov.zip')
const sha1 = createHash('sha1').update(fs.readFileSync(zip)).digest('hex')
// This is only the pack offer. The bots inspect the local ZIP and simulate status replies.
const packURL = `http://127.0.0.1:${port}/craftov.zip`
async function start () {
  assert.deepEqual(listener(), [])
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    CRAFTOV_PACK_URL: packURL, CRAFTOV_PACK_SHA1: sha1, CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '8',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: path.join(root, 'build/world-content')
  } })
  const run = { child, log: '', stdout: '' }
  server = run
  child.once('close', () => { run.closed = true })
  child.on('error', error => { run.error = error })
  child.stdin.on('error', error => { run.error = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', data => {
      run.log += data
      if (stream === child.stdout) run.stdout += data
    })
  }
  await wait(() => run.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`)), 'own server', 45000)
}

async function stop () {
  server.stopping = true
  for (const bot of clients) bot.quit()
  await wait(() => !clients.size, 'logout')
  server.child.stdin.write('stop\n')
  await wait(() => server.closed, 'shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
  const errors = server.log.split('\n').filter(line => line.includes(' ERROR ')).map(line => line.split(' - ').at(-1))
  assert.deepEqual(errors, [])
  assert.deepEqual(listener(), [])
}

async function login (suffix) {
  assert.deepEqual(listener(), [`p${server.child.pid}`, `n127.0.0.1:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  bot.lines = []
  bot._client.on('add_resource_pack', packet => {
    bot.pack = packet
    bot.reply = result => bot._client.write('resource_pack_receive', { uuid: packet.uuid, result })
  })
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.once('end', () => clients.delete(bot))
  bot.on('error', error => { bot.failure = error })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  bot.expect = (text, from = 0) => wait(() => {
    if (bot.failure) throw bot.failure
    assert(clients.has(bot), `disconnected: ${username}`)
    return bot.lines.slice(from).find(line => line.includes(text))
  }, `${username} ${text}`)
  await bot.expect('独立测试档案')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

const model = stack => stack?.componentMap.get('item_model')?.data
const terminal = bot => model(bot.inventory.slots[44])
const packed = list => list.some(item => model(item)?.startsWith('craftov:'))
const shape = page => page.slots.map(item => item && [item.type, item.count,
  [...item.componentMap.entries()].filter(([key]) => key !== 'item_model')])
const profile = bot => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')))

async function takeAndRestore (bot) {
  const before = profile(bot)
  const page = bot.currentWindow
  assert.equal(model(page.slots[33]), 'minecraft:leather_chestplate')
  await bot.clickWindow(33, 0, 0)
  const stored = await wait(() => bot.currentWindow && bot.currentWindow !== page &&
    model(bot.currentWindow.slots[21]) === 'minecraft:leather_chestplate' && bot.currentWindow, 'store carrier')
  await wait(() => profile(bot).stash.at(-1)?.contents?.length === 2, 'packed carrier saved')
  assert(!packed(stored.slots))
  assert.equal(profile(bot).loadout['9'], undefined)
  await bot.clickWindow(21, 0, 0)
  await wait(() => bot.currentWindow && bot.currentWindow !== stored && model(bot.currentWindow.slots[33]) ===
    'minecraft:leather_chestplate' && profile(bot).loadout['9']?.amount === 60, 'restore carrier')
  const after = profile(bot)
  assert.deepEqual(after.loadout, before.loadout)
  assert.deepEqual(after.stash, before.stash)
  assert(!packed(bot.currentWindow.slots))
  console.log('PASS vanilla carrier storage and retrieval preserves the whole loadout and stash')
}

async function open (bot) {
  bot.chat('/cv stash')
  await wait(() => bot.currentWindow?.slots[0] && bot.currentWindow?.slots[54 + 35], 'full stash')
  return bot.currentWindow
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  cwd = fs.mkdtempSync(path.join(root, 'build/inventory-fallback-'))
  await start()
  const [a, b, c] = await Promise.all(['a', 'b', 'c'].map(login))
  for (const bot of [a, b, c]) {
    await wait(() => bot.pack && terminal(bot), 'pack offer and carried slots')
    assert.equal(bot.pack.url, packURL)
    assert.equal(terminal(bot), 'minecraft:compass')
    assert(!packed(bot.inventory.slots))
  }
  a.reply(1)
  b.reply(2)
  c.reply(3)
  const [declined, failed, pending] = await Promise.all([a, b, c].map(open))
  for (const page of [declined, failed, pending]) {
    assert(!packed(page.slots))
    assert.equal(model(page.slots[0]), 'minecraft:chest')
    assert.equal(model(page.slots[54 + 35]), 'minecraft:compass')
    assert.equal(model(page.slots[54 + 4]), 'minecraft:gray_stained_glass_pane')
    assert.equal(model(page.slots[54 + 15]), 'minecraft:black_stained_glass_pane')
  }
  console.log('PASS pending, declined and failed downloads show only vanilla inventory models')
  await wait(() => fs.existsSync(path.join(cwd, 'minestom-data/players', a._client.uuid + '.json')), 'profile saved')
  await takeAndRestore(a)
  assert(pending.slots[33].componentMap.has('custom_name') && pending.slots[33].componentMap.has('lore'))
  const before = shape(pending)
  c.reply(4)
  c.reply(0)
  await wait(() => model(pending.slots[0]) === 'craftov:ui/tab_all' && terminal(c) === 'craftov:ui/terminal', 'pack loaded with stash open')
  assert.equal(c.currentWindow, pending)
  assert.deepEqual(shape(pending), before)
  assert.equal(model(pending.slots[54 + 4]), 'craftov:ui/locked_rig')
  assert.equal(model(pending.slots[54 + 35]), 'craftov:ui/terminal')
  for (const bot of [a, b]) {
    assert.equal(terminal(bot), 'minecraft:compass')
    assert(!packed(bot.currentWindow.slots))
  }
  console.log('PASS late success refreshes both inventory halves in place for one viewer')
  for (const bot of [a, c]) {
    const page = bot.currentWindow
    await bot.clickWindow(51, 0, 0)
    await wait(() => bot.currentWindow && bot.currentWindow !== page && bot.currentWindow.slots[bot.currentWindow.inventoryStart + 35], 'secure after refresh')
    assert.equal(packed(bot.currentWindow.slots), bot === c)
    bot.closeWindow(bot.currentWindow)
  }
  c.quit()
  await wait(() => !clients.has(c), 'disconnect')
  const reconnect = await login('c')
  await wait(() => reconnect.pack && terminal(reconnect), 'fresh connection')
  reconnect.reply(1)
  assert(!packed((await open(reconnect)).slots))
  console.log('PASS menu clicks work in both layouts and reconnect forgets pack state')
  await stop()
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => [bot.username, terminal(bot), bot.lines.slice(-3), bot.failure]), server?.log.slice(-1200))
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
