// node tools/minestom/carry-order-test.js after :platform:minestom:installDist.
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
const port = Number(process.env.PORT ?? 26420)
assert([26420, 27077].includes(port))
const modelPack = require('./model-pack')(port)
const { text } = modelPack
const username = 'Order' + randomBytes(4).toString('hex')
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
      ...modelPack.env,
      CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '20'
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
  await login()
}

async function login () {
  const session = mineflayer.createBot({ host: '127.0.0.1', port, username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
  const modelsReady = modelPack.attach(session)
  bot = session
  session.lines = []
  session.on('messagestr', (line, type) => { if (type !== 'game_info') session.lines.push(line) })
  session.on('windowOpen', window => opened.add(window))
  session._client.on('window_items', packet => {
    const page = session.currentWindow
    if (page?.id !== packet.windowId) return
    page.revision = packet.stateId
    page.syncs = (page.syncs || 0) + 1
  })
  session.on('error', error => { session.failure = error })
  session.on('kicked', reason => { session.failure = Error(`Kicked: ${JSON.stringify(reason)}`) })
  session.once('end', () => {
    session.ended = true
    session.failure ??= Error('Unexpected disconnect')
  })
  await message('独立测试档案', 0)
  await wait(modelsReady, 'Craftov pack and inventory projection')
  uuid ??= bot._client.uuid
  assert.match(uuid, /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i)
  assert.equal(bot._client.uuid, uuid)
}

async function stop () {
  await logout()
  server.child.stdin.write('stop\n')
  await wait(() => server.closed, 'clean shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
}

async function logout () {
  if (bot.failure) throw bot.failure
  server.stopping = true
  // Let the client close the lobby connection before the server shuts down its sockets.
  bot.quit()
  await wait(() => bot.ended, 'bot logout')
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
  assert(Number.isInteger(page.revision))
  bot._client.write('window_click', {
    windowId: page.id, stateId: page.revision, slot, mouseButton, mode, changedSlots: [], cursorItem: null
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

async function click (slot, mode = 0, button = 0) {
  const previous = bot.currentWindow
  tap(previous, slot, mode, button)
  return pageAfter(previous, '仓库')
}

async function rejectOld (old, slot, mode = 0) {
  const current = bot.currentWindow
  const { revision, syncs } = current
  const mark = bot.lines.length
  const before = profile()
  assert.equal(old.id, current.id)
  tap(old, slot, mode)
  await wait(() => bot.currentWindow !== current || current.syncs > syncs, 'old click resync')
  await sleep(120)
  assert(bot.currentWindow === current, `stale click changed the page at ${current.id}/${revision}`)
  assert.equal(current.revision, revision)
  assert(!bot.lines.slice(mark).some(line => /已入库|已整理|已出售/.test(line)))
  assert.deepEqual(profile(), before)
}

async function wrap (first) {
  assert.equal(first.revision, 0)
  let page = first
  let terminal
  const history = [first]
  for (let round = 1; round <= 2; round++) {
    if (round === 1) {
      bot.chat('/cv menu chest')
      terminal = await wait(() => bot.currentWindow !== first && opened.has(bot.currentWindow) && bot.currentWindow, 'terminal')
      assert.equal(terminal.revision, 1)
      page = await click(11)
      assert.equal(page.revision, 0)
    } else {
      page = await click(0)
      // A terminal's old slot 11 would now withdraw a stash item.
      await rejectOld(terminal, 11)
      assert.equal(page.revision, 2)
      page = await click(0)
      console.log('PASS same-ID terminal click rejected on stash, current tab still works')
    }
    for (let i = 2; i < 127; i++) page = await click(0)
    console.log(`Reused stash ID ${page.id}, revision ${page.revision}`)
    for (const old of history) {
      await rejectOld(old, 54, 1)
      await rejectOld(old, 45)
      await rejectOld(old, 9)
      assert.notEqual(page.revision, old.revision)
    }
    assert(page.revision > 0 && page.revision <= 32767)
    history.push(page)
  }
  await bot.clickWindow(53, 0, 0)
  const second = await pageAfter(page, '仓库')
  assert.equal(model(second.slots[45]), 'craftov:ui/arrow_left')
  await click(45)
  console.log('PASS two full ID cycles, stale zero and positive revisions, resync and native click')
}

const screws = amount => ({ id: 'screws', amount })
const pack = { id: 'pack_1', amount: 1, uid: 'packed', contents: [
  { id: 'gold_bar', amount: 1, uid: 'inside', oldField: { v: 4 } }
] }
const loadout = {
  3: screws(2), 4: { ...screws(1), uid: 'numbered' },
  9: screws(3), 11: { id: 'bandage', amount: 2 },
  18: screws(2), 19: { id: 'bandage', amount: 1 }, 20: pack,
  36: { id: 'pack_1', amount: 1 }, 37: { id: 'rig_1', amount: 1 }
}

async function reconnect () {
  await logout()
  await sleep(450)
  server.stopping = false
  await login()
}

async function exercise () {
  await stop()
  const stash = [screws(4), ...Array.from({ length: 24 }, (_, i) => ({ id: 'tape', amount: 1, uid: `old-${i}` }))]
  seed({ briefed: true, tutorialDone: true, stashCapacity: 27, loadout, stash, secure: [screws(1)], mailbox: [] })
  await start()
  const original = await open('stash', '仓库')
  assert.equal(model(original.slots[45]), 'craftov:ui/info_tidy')
  assert.equal(model(original.slots[53]), 'craftov:ui/arrow_right')
  await wrap(original)
  const second = await click(53)
  assert.equal(model(second.slots[45]), 'craftov:ui/arrow_left')
  await click(45)
  await twice(45, '已整理胸挂与背包，合并后空出 2 格', '仓库')
  await wait(() => profile().loadout[9]?.amount === 3, 'tidy save')
  const sorted = profile()
  assert.deepEqual(sorted.loadout[3], screws(2))
  assert.deepEqual(sorted.loadout[18], pack)
  assert.deepEqual(sorted.loadout[19], screws(5))
  assert.deepEqual(sorted.stash, stash)
  assert.deepEqual(sorted.secure, [screws(1)])
  tap(original, 54, 1)
  await sleep(200)
  assert.deepEqual(profile().loadout, sorted.loadout)
  console.log('PASS page arrows, two freed cells, preserved hotbar, nested UID and legacy data, stale window')

  // Arm a sale before topping up the selected stack. Its old confirmation must expire.
  await click(9, 1)
  const armed = await click(48)
  assert.equal(model(armed.slots[48]), 'craftov:ui/info_sell_confirm')
  const batch = await twice(54 + 19 - 9, '已入库 7 件', '仓库', 1)
  assert.equal(model(batch.slots[48]), 'craftov:ui/icon_sell')
  tap(armed, 48)
  await wait(() => profile().stash.length === 27, 'partial deposit save')
  const partial = profile()
  assert.equal(partial.money, sorted.money)
  assert.deepEqual(partial.stash[0], screws(5))
  assert.deepEqual(partial.stash[25], screws(5))
  assert.deepEqual(partial.stash[26], loadout[4])
  assert.deepEqual(partial.loadout[19], screws(1))
  assert.equal(partial.loadout[3], undefined)
  assert.equal(partial.loadout[4], undefined)
  assert.deepEqual(partial.loadout[18], pack)
  assert.deepEqual(partial.secure, [screws(1)])
  assert.deepEqual(partial.mailbox, [])
  await twice(54 + 18 - 9, '仓库空间不足', '仓库', 1)
  await reconnect()
  const refreshed = await open('stash', '仓库')
  assert.equal(model(refreshed.slots[54 + 18 - 9]), 'craftov:pack_1')
  await stop()
  await start()
  assert.deepEqual(profile().stash, partial.stash)
  assert.deepEqual(profile().loadout, partial.loadout)
  assert.equal(profile().money, sorted.money)
  console.log('PASS shift deposit 7 of 8, full stash refusal, armed sale cancelled, reconnect and restart')

  await stop()
  seed({ loadout, stash: [], stashCapacity: 120, secure: [], mailbox: [], level: 10 })
  await start()
  bot.chat('/cv queue proving NORMAL')
  await message('· proving · 小队', 0)
  const departure = profile()
  assert(departure.activeRaid)
  await open('bag', '行动背包')
  const bag = await twice(45, '已整理胸挂与背包', '行动背包')
  assert.equal(model(bag.slots[9]), 'craftov:bandage')
  assert.equal(bag.slots[9].count, 3)
  assert.equal(bag.slots[19].count, 5)
  await reconnect()
  await message('· proving · 小队', 0)
  const again = await open('bag', '行动背包')
  assert.equal(again.slots[9].count, 3)
  assert.equal(again.slots[19].count, 5)
  assert.equal(profile().activeRaid, departure.activeRaid)
  assert.deepEqual(profile().loadout, departure.loadout)
  assert.deepEqual(profile().deployment, departure.deployment)
  await stop()
  await start()
  assert(!profile().activeRaid)
  assert.deepEqual(profile().loadout, loadout)
  assert.deepEqual(profile().stash, [])
  console.log('PASS raid reconnect retained sorted cells, stop and recovery restored unsorted departure exactly')
  await stop()
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use an independent worktree')
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/carry-order-'))
  await start()
  await exercise()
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
