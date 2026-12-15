// node tools/minestom/stash-actions-test.js after :platform:minestom:installDist.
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
const carriers = process.argv.includes('--carrier')
const partial = process.argv.includes('--partial')
const compact = process.argv.includes('--short')
const port = compact ? 26985 : partial ? 26867 : carriers ? 26861 : 26291
const modelPack = require('./model-pack')(port)
const { text } = modelPack
const username = 'Stash' + randomBytes(4).toString('hex')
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
  await connect()
}

async function connect () {
  const current = server
  assert.deepEqual(listener(), [`p${current.child.pid}`, `n127.0.0.1:${port}`])
  const session = mineflayer.createBot({ host: '127.0.0.1', port, username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
  const modelsReady = modelPack.attach(session)
  bot = session
  session.lines = []
  session.carrySync = 0
  session.on('messagestr', (line, type) => { if (type !== 'game_info') session.lines.push(line) })
  session.on('windowOpen', window => opened.add(window))
  for (const event of ['window_items', 'set_slot']) session._client.on(event, packet => {
    if (session.currentWindow?.id === packet.windowId) session.currentWindow.revision = packet.stateId
    if (packet.windowId === 0) {
      session.carryRevision = packet.stateId
      if (event === 'window_items') session.carrySync++
    }
    if (packet.carriedItem?.itemCount) current.error = Error('Unexpected cursor item')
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

const model = item => item?.componentMap.get('item_model')?.data
async function open (cmd, title) {
  const previous = bot.currentWindow
  bot.chat('/cv ' + cmd)
  return pageAfter(previous, title)
}

async function pageAfter (previous, title, cells = 54) {
  const page = await wait(() => bot.currentWindow !== previous && opened.has(bot.currentWindow) && bot.currentWindow, title)
  assert(text(page.title).startsWith(title), text(page.title))
  assert.equal(page.inventoryStart, cells)
  return page
}

// A second click on exactly the same page must not act on its replacement.
function tap (page, slot, mode = 0, mouseButton = 0) {
  bot._client.write('window_click', {
    windowId: page.id, stateId: page.revision ?? 0, slot, mouseButton, mode, changedSlots: [], cursorItem: null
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

function appraisal (window, expected) {
  assert.equal(text(window.slots[window.inventoryStart - 5].customName), `仓库总价值 ◈${expected.toLocaleString('en-US')}`)
}

async function exercise () {
  for (const [slot, title] of [[49, '商人'], [50, '系统邮件']]) {
    const stash = await open('stash', '仓库')
    tap(stash, slot, 0, 1)
    bot.closeWindow(await pageAfter(stash, title, 27))
    await sleep(150)
  }
  console.log('PASS retained trader and system mail shortcuts')
  await stop()
  const stash = Array.from({ length: 24 }, (_, i) => ({ id: 'tape', amount: 1, uid: 'tape-' + i }))
  stash.push({ id: 'pack_1', amount: 1 }, { id: 'screws', amount: 1 })
  seed({ money: 2500, loadout: {}, stash, stats: { sold_value: 7 } })
  await start()
  appraisal(await open('stash', '仓库'), 14100)
  await click(9, 1)
  appraisal(await click(53), 14100)
  await click(47)
  await click(10)
  appraisal(await click(6), 14100)
  appraisal(await click(46), 14100)
  const sorted = await click(0)
  appraisal(sorted, 14100)
  assert.equal(model(sorted.slots[9]), 'craftov:pack_1')
  assert.equal(model(sorted.slots[10]), 'craftov:tape')
  assert.equal(sorted.slots[10].componentMap.get('enchantment_glint_override').data, true)
  assert(text(sorted.slots[48].customLore[0]).includes('◈413'))
  tap(sorted, 48)
  tap(sorted, 48)
  const armed = await pageAfter(sorted, '仓库')
  assert.equal(model(armed.slots[48]), 'craftov:ui/info_sell_confirm')
  const expired = await pageAfter(armed, '仓库')
  assert.equal(model(expired.slots[48]), 'craftov:ui/icon_sell')
  assert.equal(profile().money, 2500)
  tap(armed, 48)
  await click(48)
  const worn = await click(9, 0, 1)
  appraisal(worn, 11100)
  assert.equal(model(worn.slots[42]), 'craftov:pack_1')
  assert.equal(model(worn.slots[48]), 'craftov:ui/icon_sell')
  await wait(() => profile().loadout[36]?.id === 'pack_1', 'worn backpack saved')
  assert.equal(profile().money, 2500)
  console.log('PASS cross-page selection and quote, stale window, timeout and right-click equipment')
  await click(48)
  const sold = await twice(48, '已出售 2 件，获得 ◈413', '仓库')
  appraisal(sold, 10350)
  assert.equal(model(sold.slots[48]), 'craftov:ui/icon_sell')
  assert.equal(profile().money, 2913)
  assert.equal(profile().stats.sold_value, 420)
  assert.deepEqual(profile().stash.map(i => i.uid), stash.slice(1, 24).map(i => i.uid))
  const saved = profile()
  await stop()
  await start()
  assert.deepEqual(profile(), saved)
  console.log('PASS one sale, exact selected IDs, balance and sold_value after restart')
}

async function failedSave (kind = 'sale') {
  const mail = kind === 'mailbox'
  let page = mail ? await open('mailbox', '暂存箱') : await open('stash', '仓库')
  if (kind === 'short') page = await shortClick(25)
  if (kind === 'sale') {
    await click(9, 1)
    page = await click(48)
  }
  const saved = profile()
  const file = path.join(cwd, 'minestom-data', 'players', uuid + '.json')
  const before = fs.readFileSync(file)
  // A local pending journal makes the next replacement fail without changing the profile.
  fs.writeFileSync(file + '.unsaved', 'private test only', { flag: 'wx' })
  server.stopping = true
  const mark = bot.lines.length
  const openedAfterFailure = []
  bot.on('windowOpen', window => openedAfterFailure.push(window.id))
  tap(page, kind === 'short' ? 0 : mail ? 42 : kind === 'sale' ? 48 : 9)
  await wait(() => bot.ended, 'failed save disconnect')
  assert(bot.failure?.message.includes('档案读写失败'), bot.failure?.message)
  assert(!bot.lines.slice(mark).some(line => /已取出|容器和内容已入库|已出售/.test(line)))
  if (kind !== 'sale') assert.deepEqual(openedAfterFailure, [], 'uncommitted inventory redraw')
  server.child.stdin.write('stop\n')
  await wait(() => server.closed, 'writer shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
  assert.deepEqual(fs.readFileSync(file), before)
  fs.unlinkSync(file + '.unsaved')
  await start()
  assert.deepEqual(profile(), saved)
  await stop()
  console.log('PASS write failure disconnect, no acknowledgement, original save and clean restart', kind)
}

function windowZero () {
  assert(bot.carryRevision > 0, 'missing player inventory revision')
  return { id: 0, revision: bot.carryRevision }
}

async function carrierSwaps () {
  await stop()
  const item = (id, uid, contents) => ({ id, uid, amount: 1, future: { tag: uid }, ...(contents ? { contents } : {}) })
  const inside = [item('rig_1', 'nested', [item('tape', 'inner')]), item('battery', 'last')]
  const incoming = [item('rig_2', 'spare', [item('screws', 'bolt')]), item('copper_coil', 'coil')]
  const first = item('pack_2', 'old')
  const second = item('pack_1', 'new')
  const keep = item('tape', 'keep')
  const oldRig = item('rig_2', 'old-rig')
  const newRig = item('rig_1', 'new-rig')
  const pocket = item('battery', 'rig-cell')
  const supply = item('tape', 'rig-supply')
  const stored = [{ ...second, contents: incoming }, { ...newRig, contents: [supply] }, keep]
  const original = { 36: first, 18: inside[0], 29: inside[1], 37: oldRig, 14: pocket }
  const fixed = { money: 73000, secure: [item('screws', 'safe')], mailbox: [item('tape', 'mail')] }
  const setup = { ...fixed, stashCapacity: 7, loadout: original, stash: stored }
  seed(setup)
  await start()
  let page = await open('stash', '仓库')
  appraisal(page, 15900)
  const initial = profile()
  for (const [field, value] of Object.entries(setup)) assert.deepEqual(initial[field], value)
  await click(11, 1)
  page = await click(48)
  tap({ id: page.id, revision: (page.revision ?? 0) + 1 }, 9)
  await sleep(180)
  assert.equal(bot.currentWindow, page)
  assert.deepEqual(profile(), initial)
  const next = await twice(9, '已取出容器', '仓库')
  appraisal(next, 19730)
  const after = { 36: second, 18: incoming[0], 19: incoming[1], 37: oldRig, 14: pocket }
  const repacked = { ...first, contents: inside }
  assert.deepEqual(profile().loadout, after)
  assert.deepEqual(profile().stash, [stored[1], keep, repacked])
  assert.equal(model(next.slots[42]), 'craftov:pack_1')
  assert.equal(model(next.slots[48]), 'craftov:ui/icon_sell')
  assert.equal(next.slots[10].componentMap.get('enchantment_glint_override')?.data, true)
  tap(page, 9, 0, 1)
  await sleep(180)
  assert.equal(bot.currentWindow, next)
  assert.deepEqual(profile().loadout, after)
  await twice(9, '已取出容器', '仓库', 0, 1)
  const saved = profile()
  assert.deepEqual(saved.loadout, { 36: second, 18: incoming[0], 19: incoming[1], 37: newRig, 9: supply })
  assert.deepEqual(saved.stash, [keep, repacked, { ...oldRig, contents: [pocket] }])
  for (const [field, value] of Object.entries(fixed)) assert.deepEqual(saved[field], value)
  await stop()
  await start()
  assert.deepEqual(profile(), saved)
  console.log('PASS full stash, nested swap, sparse cells, stale revision, duplicate clicks, retained selection and restart')

  await stop()
  const conflict = item('pack_1', 'same', [item('rig_2', 'inner-rig', [item('tape', 'safe')])])
  seed({ ...setup, stash: [conflict, item('pack_1', 'small')], stashCapacity: 4 })
  await start()
  page = await open('stash', '仓库')
  const blocked = profile()
  for (const slot of [9, 10]) {
    const mark = bot.lines.length
    tap(page, slot, 0, 1)
    await message('无法移动', mark)
    assert.equal(bot.currentWindow, page)
    assert.deepEqual(profile(), blocked)
  }
  await stop()
  assert.deepEqual(profile(), blocked)
  console.log('PASS nested UID collision and insufficient displaced space preserve every item')
  seed({ ...setup, stashCapacity: 13 })
  await start()
  await open('stash', '仓库')
  appraisal(await twice(42, '容器和内容已入库', '仓库'), 32730)
  assert.deepEqual(profile().stash, [...stored, repacked])
  assert.deepEqual(profile().loadout, { 37: oldRig, 14: pocket })
  bot.closeWindow(bot.currentWindow)
  await sleep(180)
  const mark = bot.lines.length
  tap(windowZero(), 7, 1)
  await message('容器和内容已入库', mark)
  assert.deepEqual(profile().loadout, {})
  assert.deepEqual(profile().stash, [...stored, repacked, { ...oldRig, contents: [pocket] }])
  await stop()
  console.log('PASS packed removal through the stash and window zero uses the same durable save')
  // A packed rig cannot be swapped into an ordinary cell. Once the old rig has been
  // packed into storage, the same incoming rig can be worn and its contents unpacked.
  seed({ ...setup, stashCapacity: 13 })
  await start()
  const previousRig = windowZero()
  const before = profile()
  async function swapRig (expected) {
    const mark = bot.lines.length
    tap(windowZero(), 18)
    await message('已选中', mark)
    tap(windowZero(), 7)
    await message(expected, mark)
  }
  await swapRig('无法移动')
  assert.deepEqual(profile(), before)
  tap(windowZero(), 7, 1)
  await message('容器和内容已入库', 0)
  await swapRig('已更换容器')
  const equipped = profile()
  assert.deepEqual(equipped.loadout, { 36: first, 29: inside[1], 37: item('rig_1', 'nested'), 9: inside[0].contents[0] })
  assert.deepEqual(equipped.stash, [...stored, { ...oldRig, contents: [pocket] }])
  const fresh = windowZero()
  assert.notEqual(fresh.revision, previousRig.revision)
  const sync = bot.carrySync
  tap(previousRig, 7, 1)
  tap({ id: 0, revision: 0 }, 7, 1)
  await wait(() => bot.carrySync >= sync + 2, 'rejected stale and zero revisions resynced')
  assert.deepEqual(windowZero(), fresh)
  assert.deepEqual(profile(), equipped)
  await stop()
  await start()
  assert.deepEqual(profile(), equipped)
  tap(windowZero(), 7, 1)
  await message('容器和内容已入库', 0)
  assert.deepEqual(profile().stash.at(-1), inside[0])
  await stop()
  console.log('PASS stale and zero window-zero replay rejected after replacement, current Shift accepted')
  console.log('PASS rejected packed return to a carry cell, legal equip after deposit and restart')
  seed(setup)
  await start()
  await failedSave('swap')
  seed({ ...setup, stashCapacity: 13 })
  await start()
  await failedSave('mailbox')
  await start()
  await open('mailbox', '暂存箱')
  const mailbox = await twice(42, '容器和内容已入库', '暂存箱')
  assert.equal(model(mailbox.slots[9]), 'craftov:tape')
  const fromMail = profile()
  assert.deepEqual(fromMail.mailbox, fixed.mailbox)
  assert.deepEqual(fromMail.loadout, { 37: oldRig, 14: pocket })
  assert.deepEqual(fromMail.stash, [...stored, repacked])
  await stop()
  await start()
  assert.deepEqual(profile(), fromMail)
  await stop()
  console.log('PASS mailbox gear deposited once, unchanged mailbox and exact restart')
}

async function partialWithdrawal () {
  await stop()
  const screws = amount => ({ id: 'screws', amount })
  const tape = { id: 'tape', amount: 5 }
  const other = { id: 'battery', amount: 1, uid: 'other' }
  const fixed = { money: 42900, secure: [{ id: 'battery', amount: 2 }],
    mailbox: [{ id: 'copper_coil', amount: 1, uid: 'mail', legacy: { slot: 2 } }] }
  const loadout = { 3: screws(4), 4: tape, 5: tape, 6: tape, 7: tape }
  const setup = { ...fixed, loadout, stash: [screws(5), screws(5), other] }
  seed(setup)
  await start()
  const original = profile()
  const total = p => [...Object.values(p.loadout), ...p.stash]
    .filter(item => item.id === 'screws').reduce((sum, item) => sum + item.amount, 0)
  await open('stash', '仓库')
  await click(9, 1)
  await click(11, 1)
  const quoted = await click(48)
  appraisal(quoted, 3380)
  assert.equal(model(quoted.slots[48]), 'craftov:ui/info_sell_confirm')
  const changed = await twice(9, '已取出 1 件，原叠剩余 4 件', '仓库')
  appraisal(changed, 3080)
  assert.equal(model(changed.slots[48]), 'craftov:ui/icon_sell')
  assert(!changed.slots[9].componentMap.get('enchantment_glint_override')?.data)
  assert(changed.slots[11].componentMap.get('enchantment_glint_override')?.data)
  const saved = profile()
  assert.deepEqual(saved, { ...original, loadout: { ...loadout, 3: screws(5) }, stash: [screws(4), screws(5), other] })
  assert.equal(total(saved), 14)
  const mark = bot.lines.length
  tap(changed, 9)
  await message('携行空间不足', mark)
  assert.deepEqual(profile(), saved)
  const previous = bot
  bot = null
  previous.quit()
  await wait(() => previous.ended, 'logout after partial withdrawal')
  await connect()
  assert.deepEqual(profile(), saved)
  await open('stash', '仓库')
  const room = await click(54 + 27 + 4)
  appraisal(room, 5330)
  await wait(() => !profile().loadout[4], 'free pocket')
  const before = profile()
  tap(quoted, 9)
  tap(changed, 9)
  tap({ id: room.id, revision: (room.revision ?? 0) + 1 }, 9)
  await sleep(250)
  assert.equal(bot.currentWindow, room)
  assert.deepEqual(profile(), before)
  const next = await twice(9, '已取出 4 件', '仓库', 0, 1)
  appraisal(next, 4130)
  assert.equal(model(next.slots[9]), 'craftov:screws')
  tap(room, 9) // Same icon in the same screen position, now a different stash record.
  await sleep(240)
  const done = profile()
  assert.deepEqual(done.loadout, { ...loadout, 3: screws(5), 4: screws(4) })
  assert.deepEqual(done.stash, [screws(5), other, tape])
  for (const [key, value] of Object.entries(fixed)) assert.deepEqual(done[key], value)
  assert.equal(total(done), 14)
  await stop()
  await start()
  assert.deepEqual(profile(), done)
  await stop()
  console.log('PASS partial and whole withdrawal, quote invalidation, stale clicks, reconnect and restart, 14 units conserved')
  seed(setup)
  await start()
  await failedSave('partial')
}

async function shortClick (slot, mode = 0, button = 0, cells = 27) {
  const old = bot.currentWindow
  // Both clicks carry the same network revision. A redraw must consume at most one.
  tap(old, slot, mode, button)
  tap(old, slot, mode, button)
  const current = await pageAfter(old, '仓库', cells)
  assert(current.revision > 0 || cells === 54)
  return current
}

async function shortStash () {
  await stop()
  const tapes = Array.from({ length: 24 }, (_, i) => ({ id: 'tape', amount: 1, uid: 'stored-' + i }))
  const screws = { id: 'screws', amount: 1, uid: 'last' }
  const carry = { id: 'battery', amount: 2, uid: 'lower' }
  seed({ money: 2500, stats: { sold_value: 7 }, loadout: { 3: carry }, stash: [...tapes, screws] })
  await start()
  await open('stash', '仓库')
  const initial = await shortClick(25)
  appraisal(initial, 11100)
  const old = profile()
  const categories = await shortClick(17)
  for (const [mode, button] of [[0, 0], [1, 0], [2, 40]]) tap(categories, 27 + 27 + 3, mode, button)
  await sleep(200)
  assert(bot.currentWindow === categories)
  assert.deepEqual(profile(), old)
  await shortClick(6)
  await shortClick(0, 1)
  await shortClick(26)
  await shortClick(26)
  await shortClick(20)
  await shortClick(0)
  const offer = await shortClick(21)
  assert.equal(model(offer.slots[21]), 'craftov:ui/info_sell_confirm')
  assert(text(offer.slots[21].customLore[0]).includes('◈413'))
  const large = await shortClick(8, 0, 0, 54)
  assert.equal(model(large.slots[48]), 'craftov:ui/icon_sell')
  assert.equal(model(large.slots[9]), 'craftov:screws')
  const returned = await shortClick(25)
  assert.equal(returned.slots[0].componentMap.get('enchantment_glint_override').data, true)
  tap(offer, 21)
  await shortClick(21)
  assert.deepEqual(profile(), old)
  const sold = await shortClick(21)
  assert(text(sold.title).includes('2/2'))
  appraisal(sold, 10350)
  assert.equal(profile().money, 2913)
  assert.deepEqual(profile().stash, tapes.slice(1))
  assert.equal(profile().stats.sold_value, 420)
  const deposited = await shortClick(27 + 27 + 3)
  appraisal(deposited, 11110)
  await wait(() => !profile().loadout[3], 'hotbar deposit')
  assert.deepEqual(profile().stash, [...tapes.slice(1), carry])
  await shortClick(20)
  const taken = await shortClick(14)
  appraisal(taken, 10350)
  await wait(() => profile().stash.length === 23, 'whole withdrawal')
  assert.deepEqual(profile().loadout[3], carry)
  console.log('PASS picker blocks bottom, cross-page selection, cancelled quote, one sale and lower hotbar round trip')
  await stop()
  const outgoing = { id: 'pack_1', amount: 1, uid: 'old' }
  const incoming = { id: 'pack_2', amount: 1, uid: 'new' }
  const child = { id: 'rig_1', amount: 1, uid: 'nested', contents: [screws], future: { serial: 11 } }
  const stock = [{ ...incoming, contents: [child] }]
  const setup = { loadout: { 36: outgoing, 18: carry }, stash: stock, secure: [tapes[0]] }
  seed(setup)
  await start()
  await open('stash', '仓库')
  await shortClick(25)
  const changed = await shortClick(0, 0, 1)
  assert.equal(model(changed.slots[16]), 'craftov:pack_2')
  const stored = { ...outgoing, contents: [carry] }
  assert.deepEqual(profile().stash, [stored])
  assert.deepEqual(profile().loadout, { 36: incoming, 18: child })
  await shortClick(16)
  const after = profile()
  assert.deepEqual(after.stash, [stored, ...stock])
  assert.deepEqual(after.loadout, {})
  assert.deepEqual(after.secure, setup.secure)
  await stop()
  await start()
  assert.deepEqual(profile(), after)
  console.log('PASS packed swap, nested contents, extensions and original UIDs after restart')
  await stop()
  seed(setup)
  await start()
  await failedSave('short')
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use an independent worktree')
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/stash-actions-'))
  await start()
  if (compact) await shortStash()
  else if (partial) await partialWithdrawal()
  else {
    await exercise()
    if (carriers) await carrierSwaps()
    else await failedSave()
  }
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
