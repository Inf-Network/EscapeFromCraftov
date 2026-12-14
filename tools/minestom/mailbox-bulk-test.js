// node tools/minestom/mailbox-bulk-test.js after :platform:minestom:installDist.
// Use local exported templates. Fixtures are only written while the private server is stopped.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const port = 26305
const username = 'Mail' + randomBytes(4).toString('hex')
const opened = new WeakSet()
let cwd, server, bot, uuid, interrupted

async function wait (check, what, timeout = 12000) {
  const until = Date.now() + timeout
  while (true) {
    if (interrupted) throw interrupted
    if (server.error) throw server.error
    if (!server.stopping) {
      if (server.closed || server.child.exitCode != null || server.child.signalCode != null) throw Error('Minestom exited')
      if (bot?.failure) throw bot.failure
    }
    const result = check()
    if (result) return result
    if (Date.now() >= until) throw Error(`Timeout waiting for ${what}`)
    await sleep(35)
  }
}

async function start () {
  assert(!server || server.closed)
  bot = null
  assert(fs.existsSync(path.join(root, 'build/world-content/maps/proving.yml')))
  assert.deepEqual(listener(), [])
  const child = spawn(launcher, [], {
    cwd,
    env: {
      PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
      JAVA_OPTS: '-Djava.awt.headless=true', CRAFTOV_CONTENT: path.join(root, 'build/world-content'),
      CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '8', CRAFTOV_RECONNECT_SECONDS: '5'
    }
  })
  const current = { child, stdout: '', log: '' }
  server = current
  child.on('error', error => { current.error = error })
  child.stdin.on('error', error => { current.error = error })
  child.once('close', () => { current.closed = true })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => {
      current.log = (current.log + text).slice(-6000)
      if (stream === child.stdout) current.stdout += text
    })
  }
  // A port collision must fail before the bot attempts to connect.
  await wait(() => current.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`)), 'own server', 45000)
  assert.deepEqual(listener(), [`p${child.pid}`, `n127.0.0.1:${port}`])
  const session = mineflayer.createBot({ host: '127.0.0.1', port, username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
  bot = session
  session.lines = []
  session.on('messagestr', (line, type) => { if (type !== 'game_info') session.lines.push(line) })
  session.on('windowOpen', window => opened.add(window))
  session.on('error', error => { session.failure = error })
  session.on('kicked', reason => { session.failure = Error(`Kicked: ${JSON.stringify(reason)}`) })
  session.once('end', () => {
    session.ended = true
    session.failure ??= Error('Unexpected disconnect')
  })
  await message('独立测试档案', 0)
  uuid ??= bot._client.uuid
  assert.match(uuid, /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i)
  assert.equal(bot._client.uuid, uuid)
}

async function stop () {
  if (bot.failure) throw bot.failure
  server.stopping = true
  // Let the client close the lobby connection before the server shuts down its sockets.
  bot.quit()
  await wait(() => bot.ended, 'bot logout')
  server.child.stdin.write('stop\n')
  await wait(() => server.closed, 'clean shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
}

function message (text, from) {
  return wait(() => bot.lines.slice(from).some(line => line.includes(text)), text, 30000)
}

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

function profile () {
  const file = path.join(cwd, 'minestom-data', 'players', uuid + '.json')
  const saved = JSON.parse(fs.readFileSync(file, 'utf8'))
  assert.equal(saved.uuid, uuid)
  assert.equal(saved.name, username)
  assert.equal(saved.receivedStarter, true)
  return saved
}

function text (n) {
  if (typeof n === 'string') return n
  if (!n) return ''
  if (Array.isArray(n)) return n.map(text).join('')
  if (typeof n.type === 'string' && 'value' in n) return text(n.value)
  return text(n.text) + text(n['']) + text(n.extra)
}

const model = item => item?.componentMap.get('item_model')?.data
async function open (cmd, title) {
  const previous = bot.currentWindow
  bot.chat('/cv ' + cmd)
  return pageAfter(previous, title)
}

async function pageAfter (previous, title) {
  const page = await wait(() => bot.currentWindow !== previous && opened.has(bot.currentWindow) && bot.currentWindow, title)
  assert(text(page.title).startsWith(title), text(page.title))
  assert.equal(page.inventoryStart, 54)
  return page
}

// A second click on exactly the same page must not act on its replacement.
function tap (page, slot, mode = 0, mouseButton = 0) {
  bot._client.write('window_click', {
    windowId: page.id, stateId: 0, slot, mouseButton, mode, changedSlots: [], cursorItem: null
  })
}

async function twice (slot, result, title, mode = 0, button = 0) {
  const page = bot.currentWindow
  const mark = bot.lines.length
  tap(page, slot, mode, button)
  tap(page, slot, mode, button)
  await message(result, mark)
  const next = await pageAfter(page, title)
  await sleep(160)
  assert.equal(bot.currentWindow, next)
  assert.equal(bot.lines.slice(mark).filter(s => s.includes(result)).length, 1)
  return next
}

function seed (settings) {
  assert(server.closed && uuid)
  const file = path.join(cwd, 'minestom-data', 'players', uuid + '.json')
  fs.writeFileSync(file + '.tmp', JSON.stringify({ ...profile(), ...settings }))
  fs.renameSync(file + '.tmp', file)
}

const screws = amount => ({ id: 'screws', amount })
const legacy = { id: 'legacy_missing', amount: 17, uid: 'legacy-unique', kit: true, future: [1, null, 4],
  contents: [{ id: 'old_child', amount: 2, uid: 'old-child-uid', extra: { keep: true } }] }
const pack = { id: 'pack_1', amount: 1, uid: 'pack-uid', contents: [screws(2)] }
const claims = [{ item: { id: 'pack_1', amount: 1 }, readyAt: Date.now() + 3600000 },
  { item: { id: 'rig_1', amount: 1 }, readyAt: Date.now() + 1200000 }]
const lore = item => item.customLore.map(text).join(' ')

async function reject (slot, reason) {
  const before = profile()
  const index = bot.lines.length
  tap(bot.currentWindow, slot)
  await message(reason, index)
  assert.deepEqual(profile(), before)
}

async function exercise () {
  await stop()
  const parcels = Array.from({ length: 25 }, (_, i) => ({ id: 'screws', amount: 1, uid: 'unit-' + i }))
  seed({ briefed: true, guideMuted: true, tutorialDone: true, stashCapacity: 120, stash: [screws(4)],
    mailbox: [screws(11), legacy, pack, ...parcels], claims })
  await start()
  const stash = await open('stash', '仓库')
  assert(lore(stash.slots[50]).includes('右键打开系统邮件'))
  assert(lore(stash.slots[50]).includes('理赔途中 2 件'))
  tap(stash, 50)
  const first = await pageAfter(stash, '暂存箱')
  assert.equal(model(first.slots[48]), 'craftov:ui/icon_fill')
  assert(lore(first.slots[50]).includes('最早约 20 分钟后到账'))
  assert(JSON.stringify(first.slots[10].components).includes(legacy.id))
  tap(first, 53)
  const last = await pageAfter(first, '暂存箱')
  assert(last.slots[45] && !last.slots[53])
  const before = profile()
  tap(first, 48)
  await sleep(160)
  assert.deepEqual(profile(), before)
  const empty = await twice(48, '已领取 28 件物品', '暂存箱')
  assert(!empty.slots[9] && !empty.slots[45])
  const saved = profile()
  assert.deepEqual(saved.stash, [screws(5), screws(5), screws(5), legacy, pack, ...parcels])
  assert.deepEqual(saved.mailbox, [])
  assert.deepEqual(saved.claims, before.claims)
  assert.equal(saved.money, before.money)
  await reject(48, '暂存箱为空')
  await stop()
  await start()
  assert.deepEqual(profile(), saved)
  await stop()
  console.log('PASS both claim hints, all pages, stale and duplicate clicks, opaque records and restart')

  seed({ claims: [], stashCapacity: 3, stash: [screws(4)], mailbox: [screws(4), pack, screws(1)] })
  await start()
  const page = await open('mailbox', '暂存箱')
  assert(!lore(page.slots[50]).includes('理赔途中'))
  await twice(48, '已领取 1 件物品 · 暂存箱剩余 2 件 · 仓库空间不足', '暂存箱')
  assert.deepEqual(profile().stash, [screws(5), screws(3)])
  assert.deepEqual(profile().mailbox, [pack, screws(1)])
  await reject(48, '仓库空间不足')
  await twice(10, '已领取 1 件物品', '暂存箱')
  assert.deepEqual(profile().stash, [screws(5), screws(4)])
  assert.deepEqual(profile().mailbox, [pack])
  await stop()
  console.log('PASS stop on first oversized container, no partial move, single claim of a later entry')

  const bad = { ...screws(6), uid: 'unique' }
  seed({ stashCapacity: 120, stash: [], mailbox: [bad, screws(1)] })
  await start()
  await open('mailbox', '暂存箱')
  await reject(48, '无法移动')
  await reject(9, '无法移动')
  assert.deepEqual(profile().mailbox, [bad, screws(1)])
  assert.deepEqual(profile().stash, [])
  await stop()
  console.log('PASS an oversized UID record cannot split, merge or consume its neighbour')
}

async function movedIdentities () {
  const child = { ...screws(1), uid: 'delivered-child' }
  const worn = { id: 'pack_1', amount: 1, uid: 'delivered-pack' }
  const parcel = { ...worn, contents: [child] }
  seed({ loadout: {}, secure: [], stash: [], mailbox: [parcel, child, worn, screws(2)] })
  await start()
  await open('mailbox', '暂存箱')
  await twice(48, '已领取 1 件物品 · 暂存箱剩余 3 件 · 物品记录异常', '暂存箱')
  assert.deepEqual(profile().stash, [parcel])
  await reject(9, '无法移动')
  const page = await open('stash', '仓库')
  assert.equal(model(page.slots[9]), 'craftov:pack_1')
  tap(page, 9)
  await pageAfter(page, '仓库')
  await wait(() => profile().loadout[18]?.uid === child.uid, 'unpack into carry cells')
  assert.deepEqual(profile().loadout, { 18: child, 36: worn })
  assert.deepEqual(profile().stash, [])
  await open('mailbox', '暂存箱')
  await reject(48, '无法移动')
  await reject(10, '无法移动')
  const safe = await open('secure', '安全箱')
  const slot = safe.inventoryStart + 9 // The bottom row group starts at carry slot 9.
  assert.equal(model(safe.slots[slot]), 'craftov:screws')
  tap(safe, slot)
  await pageAfter(safe, '安全箱')
  await wait(() => profile().secure[0]?.uid === child.uid, 'move into secure storage')
  await open('mailbox', '暂存箱')
  await reject(9, '无法移动')
  await twice(11, '已领取 1 件物品 · 暂存箱剩余 2 件', '暂存箱')
  const saved = profile()
  assert.deepEqual(saved.stash, [screws(2)])
  assert.deepEqual(saved.loadout, { 36: worn })
  assert.deepEqual(saved.secure, [child])
  assert.deepEqual(saved.mailbox, [child, worn])
  await stop()
  await start()
  assert.deepEqual(profile(), saved)
  await open('mailbox', '暂存箱')
  await reject(48, '无法移动')
  await reject(9, '无法移动')
  await reject(10, '无法移动')
  await stop()
  assert.deepEqual(profile(), saved)
  console.log('PASS duplicate UIDs blocked across unpacking, wearing, secure storage, later claims and restart')
}

async function failedSave () {
  seed({ stash: [screws(4)], mailbox: [screws(3), legacy] })
  await start()
  const page = await open('mailbox', '暂存箱')
  const saved = profile()
  const file = path.join(cwd, 'minestom-data', 'players', uuid + '.json')
  const before = fs.readFileSync(file)
  fs.writeFileSync(file + '.unsaved', 'private test only', { flag: 'wx' })
  server.stopping = true
  tap(page, 48)
  await wait(() => bot.ended, 'failed save disconnect')
  assert(bot.failure?.message.includes('档案读写失败'), bot.failure?.message)
  assert(!bot.lines.some(line => line.includes('已领取')))
  server.child.stdin.write('stop\n')
  await wait(() => server.closed, 'writer shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
  assert.deepEqual(fs.readFileSync(file), before)
  fs.unlinkSync(file + '.unsaved')
  await start()
  assert.deepEqual(profile(), saved)
  await open('mailbox', '暂存箱')
  await twice(48, '已领取 2 件物品', '暂存箱')
  assert.deepEqual(profile().stash, [screws(5), screws(2), legacy])
  assert.deepEqual(profile().mailbox, [])
  await stop()
  console.log('PASS failed save without acknowledgement, original disk state and one clean retry')
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use an independent worktree')
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/mailbox-bulk-'))
  await start()
  await exercise()
  await movedIdentities()
  await failedSave()
  assert.deepEqual(listener(), [])
  console.log('PASS clean shutdown on loopback', port)
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, bot?.lines, server?.log)
}).finally(async () => {
  if (bot && !bot.ended) bot.quit()
  if (server && !server.closed) {
    server.child.stdin.write('stop\n')
    for (let i = 0; i < 200 && !server.closed; i++) await sleep(100)
    if (!server.closed) server.child.kill('SIGKILL')
  }
  if (cwd && (!server || server.closed)) fs.rmSync(cwd, { recursive: true, force: true })
})
