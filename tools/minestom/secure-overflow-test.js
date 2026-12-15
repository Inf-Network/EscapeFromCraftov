// Generated legacy profiles only. Run after :platform:minestom:installDist and tools/bot npm ci.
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
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const short = process.argv.includes('--short')
assert.deepEqual(process.argv.slice(2), short ? ['--short'] : [])
const port = Number(process.env.PORT ?? (short ? 27023 : 26292))
assert([26292, 27023, 27024, 27076].includes(port))
const modelPack = require('./model-pack')(port)
const prefix = 'secure' + randomBytes(4).toString('hex')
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
  return result.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

async function start () {
  assert.deepEqual(listener(), [])
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    ...modelPack.env,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '5',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: path.join(root, 'build/world-content')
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

async function stop () {
  server.stopping = true
  const child = server.child
  child.stdin.write('stop\n')
  await wait(() => server.closed && !clients.size, 'shutdown', 30000)
  assert.equal(child.exitCode, 0)
}

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(prefix + suffix) + '.json')
}

async function login (suffix) {
  assert.deepEqual(listener(), [`p${server.child.pid}`, `n127.0.0.1:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  const modelsReady = modelPack.attach(bot)
  clients.add(bot)
  bot.lines = []
  bot.pages = new WeakSet()
  bot.on('windowOpen', page => bot.pages.add(page))
  for (const event of ['window_items', 'set_slot']) bot._client.on(event, packet => {
    const window = bot.currentWindow
    if (window && packet.windowId === window.id) window.revision = packet.stateId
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
  bot.ask = (cmd, text) => {
    const from = bot.lines.length
    bot.chat('/cv ' + cmd)
    return bot.expect(text, from)
  }
  bot.profile = () => JSON.parse(fs.readFileSync(file(suffix), 'utf8'))
  await bot.expect('独立测试档案')
  await wait(modelsReady, 'Craftov pack and inventory projection')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

const legacy = { id: 'old_missing', amount: 23, uid: 'old-uid', kit: true, dura: 0.125,
  contents: [{ id: 'old_child', amount: 3, original: { a: null } }], future: ['old', null, 37] }
const second = { id: 'second_missing', amount: 1, uid: 'different' }
const screws = amount => ({ id: 'screws', amount })
const isolated = [
  { ...screws(6), uid: 'secure-unique' },
  { ...screws(6), attach: { legacy: 'gold_bar' } },
  { ...screws(13), batch: { value: 42 } }
]
const stored = [screws(4), { ...screws(6), uid: 'stash-unique' }, { ...screws(6), optic: 'gold_bar' }]
const statue = { id: 'lion_statue', amount: 1 }
const model = item => item?.componentMap.get('item_model')?.data

function seed (suffix, secure, loadout = {}, stash = []) {
  const name = prefix + suffix
  fs.writeFileSync(file(suffix), JSON.stringify({ name, uuid: nameToMcOfflineUUID(name), receivedStarter: true,
    briefed: true, tutorialDone: true, level: 8, money: 150000, loadout, secure, stash, mailbox: [] }), { flag: 'wx' })
}

async function page (bot, action, label = '安全箱') {
  const old = bot.currentWindow
  action()
  const current = await wait(() => {
    if (bot.failure) throw bot.failure
    return bot.currentWindow !== old && bot.pages.has(bot.currentWindow) && Number.isInteger(bot.currentWindow.revision) && bot.currentWindow
  }, label)
  assert(JSON.stringify(current.title).includes(label), JSON.stringify(current.title))
  return current
}

function tap (bot, window, slot, mouseButton = 0) {
  assert(Number.isInteger(window.revision))
  bot._client.write('window_click', { windowId: window.id, stateId: window.revision, slot, mouseButton, mode: 0,
    changedSlots: [], cursorItem: null })
}

async function twice (bot, slot, title) {
  const old = bot.currentWindow
  const next = await page(bot, () => {
    tap(bot, old, slot)
    tap(bot, old, slot)
  }, title)
  // Replay the stale click after the replacement window arrived too.
  tap(bot, old, slot)
  await bot.ask('status', '大厅')
  assert.equal(bot.currentWindow, next)
  return next
}

async function reject (bot, slot, label, mouseButton = 0) {
  const before = bot.profile()
  const old = bot.currentWindow
  const mark = bot.lines.length
  tap(bot, old, slot, mouseButton)
  await bot.expect(label, mark)
  assert.equal(bot.currentWindow, old)
  assert.deepEqual(bot.profile(), before)
}

async function quarantine (restart) {
  const bot = await login('q')
  if (!restart) {
    await page(bot, () => bot.chat('/cv secure'), '安全箱 7/3')
    for (const [i, cells] of [5, 3, 0].entries()) {
      assert.equal(model(bot.currentWindow.slots[0]), 'craftov:ui/collection_unknown')
      await twice(bot, 0, `安全箱 ${cells}/3`)
      await wait(() => bot.profile().mailbox.length === i + 1, 'indivisible record saved')
      assert.deepEqual(bot.profile().mailbox, isolated.slice(0, i + 1))
      assert.deepEqual(bot.profile().secure, isolated.slice(i + 1))
    }
  }
  await page(bot, () => bot.chat('/cv mailbox'), '暂存箱')
  for (const slot of [9, 10, 11]) {
    await reject(bot, slot, '无法移动')
    await reject(bot, slot, '无法移动', 1)
  }
  await page(bot, () => bot.chat('/cv stash'), '仓库')
  for (const slot of [10, 11]) {
    await reject(bot, slot, '无法移动')
    await reject(bot, slot, '无法移动', 1)
  }
  const p = bot.profile()
  assert.deepEqual(p.mailbox, isolated)
  assert.deepEqual(p.stash, stored)
  assert.deepEqual(p.secure, [])
  assert.deepEqual(p.loadout, {})
  const all = [...p.mailbox, ...p.stash]
  assert.deepEqual(all.filter(item => item.uid).map(item => item.uid), ['secure-unique', 'stash-unique'])
  assert.equal(all.filter(item => item.attach || item.optic).length, 2)
  console.log('PASS indivisible secure records, blocked mailbox claims and legacy stash withdrawals', restart ? 'after restart' : 'before restart')
}

async function lobby () {
  const bot = await login('a')
  const first = await page(bot, () => bot.chat('/cv secure'), '安全箱 11/3')
  assert.equal(model(first.slots[0]), 'craftov:ui/collection_unknown')
  assert(JSON.stringify(first.slots[0].components).includes('暂存箱'))
  assert.equal(model(first.slots[3]), 'craftov:lion_statue')
  await reject(bot, 84, '已超出容量')
  await twice(bot, 0, '安全箱 10/3')
  await wait(() => bot.profile().mailbox.length === 1, 'first secure return')
  assert.deepEqual(bot.profile().mailbox, [legacy])
  assert.deepEqual(bot.profile().secure, [second, screws(13), statue])
  await twice(bot, 1, '安全箱 10/3')
  await wait(() => bot.profile().loadout[3].amount === 5, 'partial merge committed')
  assert.deepEqual(bot.profile().secure, [second, screws(12), statue])
  await reject(bot, 1, '携行空间不足')
  assert.deepEqual(bot.profile().stash, [])
  const mailbox = await page(bot, () => tap(bot, bot.currentWindow, 50), '暂存箱')
  assert.equal(mailbox.slots[9]?.name, 'paper')
  assert(JSON.stringify(mailbox.slots[9].components).includes(legacy.id))
  assert(!mailbox.slots[10])
  console.log('PASS compact overflow, blocked deposit, one raw return, partial merge, stale clicks and full carry refusal')

  const multi = await login('b')
  const large = await page(multi, () => multi.chat('/cv secure'), '安全箱 6/3')
  assert.equal(model(large.slots[4]), 'craftov:ui/secure_used')
  await twice(multi, 4, '安全箱 0/3')
  await wait(() => multi.profile().secure.length === 0, 'occupied cell click')
  assert.deepEqual(multi.profile().loadout[3], statue)
  console.log('PASS occupied cell maps to exactly one record')

  const overflow = await login('p')
  const firstPage = await page(overflow, () => overflow.chat('/cv secure'), '安全箱 46/3')
  const lastPage = await page(overflow, () => tap(overflow, firstPage, 53))
  assert.equal(model(lastPage.slots[0]), 'craftov:ui/collection_unknown')
  await twice(overflow, 0, '安全箱 45/3')
  await wait(() => overflow.profile().mailbox.length === 1, 'last page return')
  assert.deepEqual(overflow.profile().mailbox, [legacy])
  assert.equal(overflow.profile().secure.length, 45)
  assert.equal(overflow.profile().secure.at(-1).id, 'old_44')
  console.log('PASS final legacy page accessible and removal returns to previous page')
}

async function failedSave () {
  const bot = await login('f')
  await page(bot, () => bot.chat('/cv secure'))
  await twice(bot, 0, '安全箱 1/3')
  await wait(() => bot.profile().secure.length === 1, 'preceding save committed')
  const before = fs.readFileSync(file('f'))
  const marker = file('f') + '.unsaved'
  fs.writeFileSync(marker, 'synthetic failure', { flag: 'wx' })
  tap(bot, bot.currentWindow, 0)
  await wait(() => !clients.has(bot), 'failed save disconnect')
  assert.match(bot.failure?.message, /档案读写失败/)
  assert.deepEqual(fs.readFileSync(file('f')), before)
  fs.unlinkSync(marker)
  await assert.rejects(login('f'), /档案读写失败/)
  assert.deepEqual(fs.readFileSync(file('f')), before)
  await stop()
  await start()
  const back = await login('f')
  assert.deepEqual(back.profile(), JSON.parse(before))
  await page(back, () => back.chat('/cv secure'))
  await twice(back, 0, '安全箱 0/3')
  await wait(() => back.profile().mailbox.length === 1, 'retry after restart')
  assert.deepEqual(back.profile().mailbox, [legacy])
  const again = await login('a')
  assert.deepEqual(again.profile().mailbox, [legacy])
  assert.deepEqual(again.profile().secure, [second, screws(12), statue])
  assert.deepEqual(again.profile().loadout[3], screws(5))
  console.log('PASS failed write kicked, old disk bytes preserved, same-process reload blocked, restart and one retry')
}

async function raid (suffix) {
  const bot = await login(suffix)
  const mark = bot.lines.length
  await bot.ask('queue proving NORMAL', '已加入匹配')
  await bot.expect('· proving · 小队 1', mark)
  const active = bot.profile()
  assert(active.activeRaid && active.deployment.raid === active.activeRaid)
  const old = await page(bot, () => bot.chat('/cv secure'), '安全箱 4/3')
  const next = await page(bot, () => tap(bot, old, 0), '安全箱 3/3')
  await page(bot, () => tap(bot, next, 0), '安全箱 2/3')
  assert.deepEqual(bot.profile().secure, [legacy, screws(13)])
  assert.deepEqual(bot.profile().mailbox, [])
  bot.closeWindow(bot.currentWindow)
  return bot
}

async function shortView (bot) {
  const large = await page(bot, () => bot.chat('/cv stash'), '仓库')
  assert.equal(large.inventoryStart, 54)
  const small = await page(bot, () => tap(bot, large, 25), '仓库')
  const secure = await page(bot, () => tap(bot, small, 24))
  assert.equal(secure.inventoryStart, 27)
  assert(secure.revision > 0)
  return secure
}

async function shortSecure () {
  const long = Array.from({ length: 55 }, (_, i) => ({ id: 'old_' + i, uid: 'serial-' + i, amount: 1, extra: { i } }))
  const tape = { id: 'tape', amount: 2 }
  seed('p', long, { 3: tape })
  seed('b', [statue])
  seed('c', [screws(5), screws(5)], { 3: tape, 4: screws(3) })
  seed('a', [legacy, second, screws(13), statue], { 3: screws(4), 4: screws(5), 5: screws(5), 6: screws(5), 7: screws(5) })
  seed('v', [legacy, screws(13)])
  await start()
  const many = await login('p')
  const first = await shortView(many)
  const original = many.profile()
  assert(modelPack.text(first.title).includes('55/3 · 超容 · 1/4'))
  await reject(many, 27 + 27 + 3, '已超出容量')
  const next = await twice(many, 26, '2/4')
  assert(JSON.stringify(next.slots[17].components).includes('old_35'))
  for (const old of [first, { id: next.id, revision: 0 }, { id: next.id, revision: next.revision + 1 }]) {
    tap(many, old, 17)
    tap(many, old, 27 + 27 + 3)
    tap(many, old, 22)
  }
  await sleep(220)
  assert(many.currentWindow === next)
  assert.deepEqual(many.profile(), original)
  await twice(many, 18, '1/4')
  await twice(many, 26, '2/4')
  await twice(many, 26, '3/4')
  await twice(many, 26, '4/4')
  const shrunk = await twice(many, 0, '3/3')
  assert.equal(shrunk.inventoryStart, 27)
  assert(!shrunk.slots[26])
  assert(JSON.stringify(shrunk.slots[17].components).includes('old_53'))
  await twice(many, 17, '53/3')
  await wait(() => many.profile().mailbox.length === 2, 'both legacy moves committed')
  const saved = { ...original, secure: long.slice(0, 53), mailbox: [long[54], long[53]] }
  assert.deepEqual(many.profile(), saved)
  const mail = await twice(many, 23, '暂存箱')
  assert.equal(mail.inventoryStart, 27)
  assert(JSON.stringify(mail.slots[0].components).includes('old_54'))
  assert.equal((await twice(many, 22, '仓库')).inventoryStart, 27)
  assert.equal((await twice(many, 24, '53/3')).inventoryStart, 27)
  assert.equal((await twice(many, 22, '仓库')).inventoryStart, 27)
  console.log('PASS 55 legacy rows, last cell 17, stale inputs, page clamp and compact returns')

  const multi = await login('b')
  const big = await shortView(multi)
  assert.equal(model(big.slots[4]), 'craftov:ui/secure_used')
  await twice(multi, 4, '安全箱 0/3')
  await wait(() => multi.profile().secure.length === 0, 'occupied cell withdrawal')
  assert.deepEqual(multi.profile().loadout[3], statue)
  const room = await login('c')
  const empty = await shortView(room)
  assert.equal(model(empty.slots[3]), 'craftov:ui/locked_secure')
  const before = room.profile()
  await twice(room, 57, '安全箱 3/3')
  await wait(() => room.profile().secure.length === 3, 'deposit from lower inventory')
  await reject(room, 58, '安全箱空间不足')
  await twice(room, 2, '安全箱 2/3')
  await wait(() => room.profile().loadout[3]?.id === 'tape', 'secure withdrawal')
  assert.deepEqual(room.profile(), before)
  const partial = await login('a')
  await shortView(partial)
  await twice(partial, 0, '安全箱 10/3')
  await twice(partial, 1, '安全箱 10/3')
  await wait(() => partial.profile().loadout[3].amount === 5, 'partial stack')
  await reject(partial, 1, '携行空间不足')
  assert.deepEqual(partial.profile().secure, [second, screws(12), statue])
  assert.deepEqual(partial.profile().mailbox, [legacy])
  console.log('PASS locked and occupied cells, capacity, deposit and take, partial stack and protected remainder')
  const active = await login('v')
  await shortView(active)
  active.closeWindow(active.currentWindow)
  await active.ask('queue proving NORMAL', '已加入匹配')
  await active.expect('· proving · 小队 1')
  const action = await page(active, () => active.chat('/cv secure'), '安全箱 4/3')
  assert.equal(action.inventoryStart, 27)
  const changed = await page(active, () => tap(active, action, 0), '安全箱 3/3')
  assert.deepEqual(active.profile().mailbox, [])
  const bag = await page(active, () => tap(active, changed, 22), '行动背包')
  assert.equal(bag.inventoryStart, 27)
  assert(bag.revision > 0)
  assert.equal(model(bag.slots[22]), 'craftov:ui/icon_stash')
  await stop()
  await start()
  const restored = await login('v')
  assert.deepEqual(restored.profile().secure, [legacy, screws(13)])
  assert.deepEqual(restored.profile().mailbox, [])
  const again = await login('p')
  assert.deepEqual(again.profile(), saved)
  const standard = await page(again, () => again.chat('/cv secure'), '安全箱 53/3')
  assert.equal(standard.inventoryStart, 54)
  await stop()
  console.log('PASS compact in-raid secure, compact bag return, void and restart without duplicated deliveries')
}

async function run () {
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/secure-overflow-'))
  fs.mkdirSync(path.dirname(file('a')), { recursive: true })
  if (short) return shortSecure()
  seed('a', [legacy, second, screws(13), statue], { 3: screws(4), 4: screws(5), 5: screws(5), 6: screws(5), 7: screws(5) })
  seed('b', [statue])
  seed('p', [...Array.from({ length: 45 }, (_, i) => ({ id: 'old_' + i, amount: 1 })), legacy])
  seed('f', [{ id: 'tape', amount: 1 }, legacy])
  seed('q', isolated, {}, stored)
  seed('d', [legacy, screws(13)])
  seed('v', [legacy, screws(13)])
  await start()
  await lobby()
  await quarantine(false)
  await failedSave()
  await quarantine(true)
  const prior = await raid('d')
  const raidId = prior.profile().activeRaid
  prior.quit()
  await wait(() => !clients.has(prior), 'disconnect during raid')
  await sleep(220)
  const dead = await login('d')
  await dead.expect('· proving · 小队 1')
  const resumed = await page(dead, () => dead.chat('/cv secure'), '安全箱 2/3')
  assert.equal(dead.profile().activeRaid, raidId)
  assert.deepEqual(dead.profile().mailbox, [])
  assert.equal(model(resumed.slots[0]), 'craftov:screws')
  assert.equal(resumed.slots[84].count, 5)
  dead.closeWindow(resumed)
  console.log('PASS reconnect retained the partial take and deferred return in the same raid')
  await dead.ask('leave confirm', '已放弃本次行动')
  await wait(() => !dead.profile().activeRaid, 'loss committed')
  assert.deepEqual(dead.profile().secure, [screws(8)])
  assert.deepEqual(dead.profile().mailbox, [legacy])
  assert.deepEqual(dead.profile().loadout, {})
  await raid('v')
  await stop()
  await start()
  const restored = await login('v')
  assert(!restored.profile().activeRaid)
  assert.deepEqual(restored.profile().secure, [legacy, screws(13)])
  assert.deepEqual(restored.profile().mailbox, [])
  const settled = await login('d')
  assert.deepEqual(settled.profile().mailbox, [legacy])
  assert.deepEqual(settled.profile().secure, [screws(8)])
  console.log('PASS loss retained only protected remainder and return, shutdown void restored both records without mail duplication')
  await stop()
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => bot.lines.slice(-6)), server?.log)
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
