// node tools/minestom/trader-test.js after :platform:minestom:installDist.
// Use local exported templates. Fixtures are only written while the private server is stopped.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { randomBytes, randomUUID } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const port = Number(process.env.PORT || 26210)
const modelPack = require('./model-pack')(port)
const { text } = modelPack
assert([26210, 26223, 26290, 27014, 27015, 27016, 27017, 27221].includes(port))
const username = 'shop' + randomBytes(5).toString('hex')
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

function listener () {
  const r = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (r.error || r.stderr || ![0, 1].includes(r.status)) throw r.error || Error(r.stderr)
  return r.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

async function start () {
  if (port >= 27014) assert.deepEqual(listener(), [])
  assert(!server || server.closed)
  bot = null
  assert(fs.existsSync(path.join(root, 'build/world-content/maps/proving.yml')))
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
  await login()
}

// Vanilla pack acknowledgements only. Never negotiate an INF viewport hint.
async function login () {
  if (port >= 27014) assert.deepEqual(listener(), [`p${server.child.pid}`, `n127.0.0.1:${port}`])
  const session = mineflayer.createBot({ host: '127.0.0.1', port, username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
  const modelsReady = modelPack.attach(session)
  bot = session
  session.lines = []
  session.dialogs = []
  const nbt = createRequire(path.join(root, 'tools/bot/package.json'))('prismarine-nbt')
  session._client.on('show_dialog', packet => session.dialogs.push(nbt.simplify(packet.dialog.data)))
  session.on('messagestr', (line, type) => { if (type !== 'game_info') session.lines.push(line) })
  session.on('windowOpen', window => opened.add(window))
  for (const event of ['window_items', 'set_slot']) session._client.on(event, packet => {
    const window = session.currentWindow
    if (window && window.id === packet.windowId) {
      window.revision = packet.stateId
      if (event === 'window_items') window.syncs = (window.syncs || 0) + 1
    }
  })
  session.on('error', error => { session.failure = error })
  session.on('kicked', reason => { session.failure = Error(`Kicked: ${JSON.stringify(reason)}`) })
  session.once('end', () => {
    session.ended = true
    if (!session.reconnecting) session.failure ??= Error('Unexpected disconnect')
  })
  await message('独立测试档案', 0)
  await wait(modelsReady, 'Craftov pack and inventory projection')
  uuid ??= bot._client.uuid
  assert.match(uuid, /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i)
  assert.equal(bot._client.uuid, uuid)
}

async function reconnect () {
  if (bot.failure) throw bot.failure
  bot.reconnecting = true
  bot.quit()
  await wait(() => bot.ended, 'viewport logout')
  await sleep(450)
  await login()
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
  if (port >= 27014) assert.deepEqual(listener(), [])
}

function message (text, from) {
  return wait(() => bot.lines.slice(from).some(line => line.includes(text)), text, 30000)
}

function command (cmd, text) {
  const from = bot.lines.length
  bot.chat('/cv ' + cmd)
  return message(text, from)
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
const slotOf = (page, key) => {
  const slot = page.slots.slice(0, 45).findIndex(item => model(item) === 'craftov:' + key)
  assert(slot >= 0, 'missing icon ' + key)
  return slot
}

async function open (cmd, title, size = 54) {
  const previous = bot.currentWindow
  bot.chat('/cv ' + cmd)
  return pageAfter(previous, title, size)
}

async function pageAfter (previous, title, size = 54) {
  const page = await nextWindow(previous, title, size)
  assert(text(page.title).startsWith(title), text(page.title))
  return page
}

async function nextWindow (previous, title, size) {
  const page = await wait(() => bot.currentWindow !== previous && opened.has(bot.currentWindow) && bot.currentWindow, title)
  assert.equal(page.inventoryStart, size)
  return page
}

// A second click on exactly the same page must not act on its replacement.
function tap (page, slot, mode = 0, mouseButton = 0) {
  assert(Number.isInteger(page.revision), 'missing window revision')
  bot._client.write('window_click', {
    windowId: page.id, stateId: page.revision, slot, mouseButton, mode, changedSlots: [], cursorItem: null
  })
}

// Use the row control before exercising the original six-row transaction slots.
// Opening the terminal here would also advance a new player's tutorial.
async function openStandard (cmd, title) {
  const compact = await open(cmd, title, 27)
  assert.equal(compact.slots[8].count, 6)
  tap(compact, 8)
  const standard = await pageAfter(compact, title, 54)
  assert.equal(standard.slots[26].count, 3)
  return standard
}

async function twice (slot, result, title, mode = 0, button = 0, size = 54) {
  const page = bot.currentWindow
  const mark = bot.lines.length
  tap(page, slot, mode, button)
  tap(page, slot, mode, button)
  await message(result, mark)
  const next = await pageAfter(page, title, size)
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

async function shopping () {
  const first = profile()
  assert.equal(first.money, 150000)
  await command('kit', '战备值超过')
  assert.deepEqual(profile(), first)
  const home = await openStandard('trader', '商人')
  assert.equal(model(home.slots[50]), 'craftov:ui/tab_medical')
  await bot.clickWindow(50, 0, 0)
  const meds = await pageAfter(home, '商人 · 医疗')
  const bandage = slotOf(meds, 'bandage')
  const afterBuy = await twice(bandage, '已购买', '商人 · 医疗')
  assert.equal(profile().money, first.money - 920)
  assert.equal(profile().loadout['3'].amount, 3)
  assert.equal(afterBuy.slots[84].count, 3)
  // A stale window id and a normal price inquiry must both be read-only.
  const before = profile()
  tap(meds, bandage)
  const mark = bot.lines.length
  await bot.clickWindow(84, 0, 0)
  await message('收购价 ◈1,320', mark)
  assert.deepEqual(profile(), before)
  const afterSale = await twice(84, '已出售', '商人 · 医疗', 1)
  const sold = profile()
  assert.equal(sold.money, first.money - 920 + 1320)
  assert.equal(sold.stats.sold_value, 1320)
  assert(!sold.loadout['3'])
  assert.deepEqual(sold.stash, first.stash)
  assert(!afterSale.slots[84])
  console.log('PASS duplicate buy/sale, stale window, price inquiry and single payout')
  await command('queue proving NORMAL', '已加入匹配')
  await command('trader', '请回到大厅')
  await command('kit', '请回到大厅')
  await command('mail', '请回到大厅')
  await command('cancel', '已取消匹配')
  assert.deepEqual(profile(), sold)
  await stop()
  await start()
  assert.deepEqual(profile(), sold)
  console.log('PASS queue exclusion and restart after trade')
}

async function letters () {
  await stop()
  const letter = (id, money, items) => ({ id, money, items, time: Date.now(), title: '测试信 ' + id,
    body: '第一段\n第二段 <gold>', claimed: false, futureField: { important: true } })
  seed({ money: 123, stash: [], stashCapacity: 2, loadout: {}, mail: [
    letter('blocked', 33, [{ id: 'screws', amount: 1 }]),
    letter('plain', 0, []),
    letter('parcel', 700, [{ id: 'pack_1', amount: 1, contents: [{ id: 'bandage', amount: 2 }] }])
  ] })
  await start()
  await message('3 封未读系统邮件', 0)
  const mail = await openStandard('mail', '系统邮件 · 未读 3')
  assert(text(mail.slots[0].customName).includes('parcel'))
  assert(mail.slots[0].customLore.some(line => text(line) === '第二段 <gold>'))
  await twice(0, '已领取「测试信 parcel」', '系统邮件 · 未读 2')
  const paid = profile()
  assert.equal(paid.money, 823)
  assert.equal(paid.stash.length, 1)
  assert.equal(paid.stash[0].contents[0].amount, 2)
  assert(paid.mail[2].claimed && paid.mail[2].futureField.important)
  let from = bot.lines.length
  await bot.clickWindow(2, 0, 0)
  await message('仓库空间不足', from)
  assert.deepEqual(profile(), paid)
  await twice(1, '已读「测试信 plain」', '系统邮件 · 未读 1')
  const afterRead = profile()
  assert.equal(afterRead.money, paid.money)
  assert(afterRead.mail[1].claimed && !afterRead.mail[0].claimed)
  await stop()
  await start()
  assert.deepEqual(profile(), afterRead)
  await openStandard('mail', '系统邮件 · 未读 1')
  from = bot.lines.length
  await bot.clickWindow(0, 0, 0)
  await message('邮件已读', from)
  assert.deepEqual(profile(), afterRead)
  await twice(50, '已删除 2 封', '系统邮件 · 未读 1')
  assert.deepEqual(profile().mail.map(m => m.id), ['blocked'])
  console.log('PASS plain mail, nested parcel, full stash rejection, read-only replay after restart')

  // These letters survived the removal of two definitions from a local catalog.
  await stop()
  const missing = { id: 'retired_reward', amount: 2, futureField: { opaque: true, kept: null } }
  const item = { id: 'retired_nested', amount: 1, uid: randomUUID(), futureField: [true, 42] }
  const pack = { id: 'pack_1', amount: 1, contents: [{ id: 'rig_1', amount: 1, contents: [item] }] }
  const bandage = { id: 'bandage', amount: 1 }
  seed({ money: 123, stash: [], stashCapacity: 5, mail: [
    letter('nested', 1000, [pack]),
    letter('conflict', 700, [{ ...item, uid: randomUUID(), dura: -1 }]),
    letter('later', 800, []),
    letter('unknown', 500, [bandage, missing])
  ] })
  await start()
  const legacy = await openStandard('mail', '系统邮件 · 未读 4')
  const warned = icon => icon.customLore.some(line => text(line).includes('暂时无法穿戴'))
  assert(warned(legacy.slots[3]) && warned(legacy.slots[48]))
  assert(!warned(legacy.slots[0]))
  await twice(0, '已领取「测试信 unknown」', '系统邮件 · 未读 3')
  assert.deepEqual(profile().stash, [bandage, missing])
  await twice(48, '已领取 1 封邮件，邮件附件异常', '系统邮件 · 未读 2')
  const saved = profile()
  assert.deepEqual(saved.stash, [bandage, missing, pack])
  assert.deepEqual(saved.mail.map(m => m.claimed), [true, false, false, true])
  assert.deepEqual(saved.mail[0].items, [pack])
  assert.deepEqual(saved.mail[3].items, [bandage, missing])
  assert.equal(saved.money, 1623)
  await stop()
  await start()
  assert.deepEqual(profile(), saved)
  await openStandard('mail', '系统邮件 · 未读 2')
  from = bot.lines.length
  tap(bot.currentWindow, 3)
  await message('邮件已读', from)
  assert.deepEqual(profile(), saved)
  const stash = await open('stash', '仓库')
  const bagSlot = slotOf(stash, 'pack_1')
  assert(warned(stash.slots[bagSlot]))
  from = bot.lines.length
  tap(stash, bagSlot, 0, 1)
  await message('无法移动', from)
  assert.deepEqual(profile(), saved)
  console.log('PASS opaque legacy stacks, nested UID, exact capacity, partial batch, duplicate clicks and restart')

  await stop()
  seed({ stashCapacity: 120, mail: [
    letter('duplicate', 700, [bandage, item]),
    letter('invalid', 500, [bandage, { ...missing, amount: -1 }]),
    letter('broken', 400, [{ amount: 1 }])
  ] })
  await start()
  const invalid = profile()
  await openStandard('mail', '系统邮件 · 未读 3')
  for (const slot of [0, 1, 2, 48]) {
    const mark = bot.lines.length
    tap(bot.currentWindow, slot)
    await message(slot < 2 ? '邮件附件异常' : '邮件附件编号与已有物品冲突', mark)
    assert.deepEqual(profile(), invalid, 'rejected attachment changed the original profile')
  }
  await stop()
  await start()
  assert.deepEqual(profile(), invalid, 'rejected attachments must survive a restart')
  console.log('PASS invalid and conflicting attachments rejected intact across restart')

  await stop()
  const escrow = { id: 'screws', amount: 1, uid: randomUUID() }
  const six = { id: 'screws', amount: 6 }
  seed({ money: 5000, level: 5, stash: [escrow], stashCapacity: 2, mailbox: [], mail: [
    letter('oversized', 100, [six]), letter('escrow', 900, [escrow]), letter('last', 400, [])
  ] })
  await start()
  const preview = await openStandard('mail', '系统邮件 · 未读 3')
  from = bot.lines.length
  tap(preview, 2)
  await message('仓库空间不足，附件需要 2 格', from)
  assert.equal(profile().money, 5000)
  assert.deepEqual(profile().stash, [escrow])
  // Leave a spare cell after splitting so capacity cannot hide an escrow conflict.
  await stop()
  seed({ stashCapacity: 3 })
  await start()
  await command('market list 1 300', '已上架')
  const market = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/market.json'), 'utf8'))
  const listed = market()
  const [order] = Object.values(listed.listings)
  assert.deepEqual(order.item, escrow)
  assert.equal(profile().money, 4994)
  assert.deepEqual(profile().stash, [])
  await openStandard('mail', '系统邮件 · 未读 3')
  await twice(1, '邮件附件编号与交易行托管物品冲突', '系统邮件 · 未读 3')
  assert.deepEqual(profile().stash, [])
  assert.equal(profile().money, 4994)
  assert.equal(profile().mail[1].escrowReviewUid, escrow.uid)
  assert.equal(profile().mail[1].claimed, false)
  from = bot.lines.length
  await twice(48, '已领取 1 封邮件', '系统邮件 · 未读 2')
  assert(bot.lines.slice(from).some(line => line.includes('已领取 1 封邮件') && line.includes('待核对')))
  const split = profile()
  assert.deepEqual(split.stash, [{ id: 'screws', amount: 5 }, { id: 'screws', amount: 1 }])
  assert.deepEqual(split.mail[0].items, [six])
  assert.deepEqual(split.mail[1].items, [escrow])
  assert.equal(split.mail[1].escrowReviewUid, escrow.uid)
  assert.deepEqual(split.mail.map(m => m.claimed), [true, false, false])
  assert.equal(split.money, 5094)
  assert.deepEqual(market(), listed)
  await stop()
  await start()
  assert.deepEqual(profile(), split)
  await command('market cancel ' + order.id, '已下架')
  assert.deepEqual(market().listings, {})
  assert.deepEqual(profile().mailbox, [escrow])
  await stop()
  await start()
  const returned = profile()
  assert.deepEqual(returned.mailbox, [escrow])
  assert.deepEqual(returned.stash, split.stash)
  assert.equal(returned.money, 5094)
  assert.deepEqual(returned.mail, split.mail)
  const afterCancel = await openStandard('mail', '系统邮件 · 未读 2')
  assert(text(afterCancel.slots[1].customName).includes('待核对'))
  from = bot.lines.length
  tap(afterCancel, 1)
  await message('邮件附件归属待核对', from)
  assert.deepEqual(profile(), returned)
  console.log('PASS live listing, single and bulk refusal, 5+1 split, cancellation and restart without duplicate UID')
}

async function supplies () {
  await stop()
  seed({ money: 0, loadout: {}, stash: [], stashCapacity: 120, mail: [] })
  await start()
  const from = bot.lines.length
  bot.chat('/cv kit')
  bot.chat('/cv kit')
  await message('已领取免费补给', from)
  await sleep(200)
  let saved = profile()
  const items = [...saved.stash, ...Object.values(saved.loadout)]
  assert(items.length >= 8 && items.every(record => record.kit))
  assert(saved.stats.free_kit_at > 0)
  assert.equal(saved.money, 0)
  assert.equal(bot.lines.slice(from).filter(line => line.includes('已领取免费补给')).length, 1)
  const page = await openStandard('trader', '商人')
  const slot = page.slots.findIndex((item, i) => i >= 54 && model(item) === 'craftov:bandage')
  assert(slot >= 54)
  const mark = bot.lines.length
  tap(page, slot, 1)
  await message('没有收购价', mark)
  assert.deepEqual(profile(), saved)
  await stop()
  await start()
  assert.deepEqual(profile(), saved)
  await stop()
  // Simulate the loss of the loadout without changing the award timestamp.
  seed({ loadout: {}, stash: [] })
  await start()
  saved = profile()
  await command('kit', '免费补给冷却中')
  assert.deepEqual(profile(), saved)
  await stop()
  console.log('PASS free supplies granted once, marked, non-resalable and on cooldown across restart')
}

async function failedSave () {
  seed({ money: 2500, loadout: {}, stash: [], mail: [] })
  await start()
  const home = await openStandard('trader', '商人')
  await bot.clickWindow(50, 0, 0)
  const meds = await pageAfter(home, '商人 · 医疗')
  const file = path.join(cwd, 'minestom-data', 'players', uuid + '.json')
  const before = fs.readFileSync(file)
  // A local pending journal makes the next replacement fail without changing the profile.
  fs.writeFileSync(file + '.unsaved', 'private test only', { flag: 'wx' })
  server.stopping = true
  tap(meds, slotOf(meds, 'bandage'))
  await wait(() => bot.ended, 'failed save disconnect')
  assert(bot.failure?.message.includes('档案读写失败'), bot.failure?.message)
  assert(!bot.lines.some(line => line.includes('已购买')))
  server.child.stdin.write('stop\n')
  await wait(() => server.closed, 'writer shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
  assert.deepEqual(fs.readFileSync(file), before)
  fs.unlinkSync(file + '.unsaved')
  await start()
  assert.equal(profile().money, 2500)
  assert.deepEqual(profile().loadout, {})
  await stop()
  console.log('PASS write failure disconnect, no acknowledgement, original save and clean restart')
}

async function armorService () {
  await stop()
  const kit = { id: 'helmet_2', amount: 1, dura: 0, kit: true }
  const vest = { id: 'armor_2', amount: 1, dura: 30, uid: randomBytes(8).toString('hex'), futureField: { retain: true } }
  const loadout = { 18: { id: 'armor_1', amount: 1, dura: 39.5 }, 36: { id: 'pack_1', amount: 1 }, 38: vest, 39: kit }
  const price = 7523
  const fixture = { briefed: true, guideMuted: true, loadout, money: price, stash: [vest], mailbox: [kit] }
  async function terminal () {
    const index = bot.dialogs.length
    bot.chat('/cv')
    const page = await wait(() => bot.dialogs.slice(index).find(d => text(d.title).includes('战术终端')), 'terminal')
    const button = page.actions.find(a => text(a.label) === '一键维修')
    assert(button?.action.command, 'missing terminal repair button')
    return button
  }
  async function service () {
    const home = await openStandard('trader', '商人')
    assert.equal(model(home.slots[53]), 'craftov:ui/tab_service')
    tap(home, 53)
    const tab = await pageAfter(home, '商人 · 服务')
    const slot = slotOf(tab, 'ui/icon_repair')
    assert.equal(text(tab.slots[slot].customName), '维修全部护甲')
    assert(tab.slots[slot].customLore.some(line => text(line).includes('◈7,523')))
    return slot
  }
  function repaired () {
    const saved = profile()
    assert.equal(saved.money, 0)
    assert.deepEqual(saved.loadout, { ...loadout, 18: { ...loadout[18], dura: 40 },
      38: { ...vest, dura: 60 }, 39: { ...kit, dura: 30 } })
    assert.deepEqual(saved.stash, [vest])
    assert.deepEqual(saved.mailbox, [kit])
  }
  seed(fixture)
  await start()
  const stale = await terminal()
  await terminal()
  bot.chat(stale.action.command)
  await command('status', '大厅')
  assert.equal(profile().money, price)
  // /cv status closes the previous dialog, so only a newly opened page can submit.
  const current = await terminal()
  assert(JSON.stringify(current).includes('◈7,523'))
  const from = bot.lines.length
  bot.chat(current.action.command)
  bot.chat(current.action.command)
  await message('已维修 3 件护甲，花费 ◈7,523', from)
  await sleep(200)
  assert.equal(bot.lines.slice(from).filter(s => s.includes('已维修')).length, 1)
  repaired()
  const done = await terminal()
  bot.chat(done.action.command)
  await message('没有需要维修的护甲', from)
  await stop()
  await start()
  repaired()
  await stop()
  console.log('PASS terminal quote, stale and duplicate clicks, full armor, exact charge and restart')

  seed({ ...fixture, money: price - 1 })
  await start()
  const slot = await service()
  const before = profile()
  const mark = bot.lines.length
  tap(bot.currentWindow, slot)
  await message('块币不足', mark)
  assert.deepEqual(profile(), before)
  const old = bot.currentWindow
  await command('queue proving NORMAL', '已加入匹配')
  tap(old, slot)
  await command('cancel', '已取消匹配')
  assert.deepEqual(profile(), before)
  await stop()
  console.log('PASS service quote, insufficient funds and queue exclusion')

  seed(fixture)
  await start()
  const renewed = await twice(await service(), '已维修 3 件护甲，花费 ◈7,523', '商人 · 服务')
  assert(renewed.slots[slot].customLore.some(line => text(line).includes('没有需要维修的护甲')))
  repaired()
  await stop()
  await start()
  repaired()
  await stop()
  console.log('PASS service duplicate click, updated price, protected item flags and restart')

  seed(fixture)
  await start()
  await service()
  const file = path.join(cwd, 'minestom-data', 'players', uuid + '.json')
  const bytes = fs.readFileSync(file)
  fs.writeFileSync(file + '.unsaved', 'private test only', { flag: 'wx' })
  server.stopping = true
  tap(bot.currentWindow, slot)
  await wait(() => bot.ended, 'failed repair disconnect')
  assert(bot.failure?.message.includes('档案读写失败'))
  assert(!bot.lines.some(line => line.includes('已维修')))
  server.child.stdin.write('stop\n')
  await wait(() => server.closed, 'writer shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
  assert.deepEqual(fs.readFileSync(file), bytes)
  fs.unlinkSync(file + '.unsaved')
  await start()
  assert.equal(profile().money, price)
  assert.deepEqual(profile().loadout, loadout)
  await stop()
  console.log('PASS failed repair did not acknowledge, debit or restore durability across restart')
}

async function rejectReplayed (old, panel, slot) {
  assert.equal(panel.id, old.id, 'the fixture must actually recycle the window id')
  const before = profile()
  const fresh = panel.revision
  for (const previous of [old, { id: panel.id, revision: 0 }]) {
    const count = panel.syncs
    tap(previous, slot)
    await wait(() => bot.currentWindow !== panel || panel.syncs > count, 'reject and restore the current page')
    await sleep(150)
    assert.equal(profile().money, before.money, 'a stale click changed the balance')
    assert.deepEqual(profile().mail, before.mail)
    assert.deepEqual(profile().loadout, before.loadout)
    assert.deepEqual(profile().stash, before.stash)
    assert(bot.currentWindow === panel)
    assert.equal(panel.revision, fresh)
  }
  assert(fresh > 0 && fresh !== old.revision)
}

async function vanillaViewport () {
  const saved = profile()
  async function defaults () {
    const shop = await open('trader', '商人', 27)
    const mail = await open('mail', '系统邮件', 27)
    for (const page of [shop, mail]) {
      assert.equal(page.slots[8].count, 6)
      assert(text(page.slots[8].customName).includes('切换为六行'))
    }
    // Merely opening a short trade window must not set a shared row override.
    await open('stash', '仓库', 54)
    await open('market', '交易行', 54)
    assert.deepEqual(profile(), saved, 'browsing changed the account')
  }

  await defaults()
  await openStandard('mail', '系统邮件')
  const wide = await open('trader', '商人', 54)
  assert.equal(wide.slots[26].count, 3)
  tap(wide, 26)
  await pageAfter(wide, '商人', 27)
  await open('mail', '系统邮件', 27)
  await openStandard('trader', '商人')
  await reconnect()
  await defaults()

  // A terminal preference survives a new connection. A later per-window
  // override deliberately disagrees with it and must expire on logout.
  const previous = bot.currentWindow
  bot.chat('/cv menu chest')
  const terminal = await nextWindow(previous, 'six-row terminal', 54)
  // The painted terminal prefixes its title with both the backdrop and translated labels.
  assert(text(terminal.title).includes('战术终端'), text(terminal.title))
  await open('trader', '商人', 54)
  const letters = await open('mail', '系统邮件', 54)
  tap(letters, 26)
  await pageAfter(letters, '系统邮件', 27)
  await open('trader', '商人', 27)
  await reconnect()
  await open('mail', '系统邮件', 54)
  await open('trader', '商人', 54)

  await bot.closeWindow(bot.currentWindow)
  const mark = bot.dialogs.length
  bot.chat('/cv menu auto')
  await wait(() => bot.dialogs.slice(mark).some(page => text(page.title).includes('战术终端')), 'automatic vanilla dialog')
  await defaults()
  await reconnect()
  await defaults()
  console.log('PASS unreported viewport, local row toggles, explicit six rows, auto and same-server reconnect')
}

async function compactWindows () {
  await stop()
  const mail = Array.from({ length: 46 }, (_, i) => ({ id: 'fixture-' + i, title: '物资 ' + i,
    time: Date.now() + i, body: '验证', claimed: false, money: 10 + i, items: [], future: { i } }))
  const parcel = { id: 'pack_1', amount: 1, contents: [{ id: 'bandage', amount: 2 }] }
  mail[21].items = [parcel]
  seed({ money: 150000, stash: [], loadout: {}, mail, tutorialDone: true, briefed: true })
  await start()
  await vanillaViewport()
  const click = async (slot, title, size = 27) => {
    const old = bot.currentWindow
    tap(old, slot)
    return pageAfter(old, title, size)
  }
  const title = '系统邮件'
  const shop = '商人'
  const shown = page => page.slots.slice(0, page.inventoryStart).filter(i => i && i.customName &&
    /^(已读|未读) · 物资 /.test(text(i.customName))).map(i => Number(text(i.customName).split(' ').at(-1)))
  // An explicit compact choice restores three rows even after a manual override.
  const initial = profile()
  for (const [slot, name] of [[9, shop], [14, title]]) {
    const terminal = await open('menu compact', '战术终端', 27)
    assert(text(terminal.slots[slot].customName).includes(name === shop ? shop : '邮件'))
    const compact = await click(slot, name)
    assert.equal(compact.slots[8].count, 6)
    if (name === shop) await click(23, '商人 · 医疗')
    const old = bot.currentWindow
    // The 127th toggle opens a six-row page on the same wire ID as a real short window.
    let page = old
    for (let i = 0; i < 127; i++) page = i % 2 ? await click(26, name) : await click(8, name, 54)
    assert.equal(page.inventoryStart, 54)
    if (name === shop) assert.equal(model(page.slots[0]), 'craftov:bandage')
    else assert.equal(shown(page)[0], 45)
    await rejectReplayed(old, page, 0)
    assert.deepEqual(profile(), initial)
    console.log('PASS compact terminal to', name, 'recycled three to six rows', old.id, old.revision, page.revision)
  }
  const first = await open('mail', title)
  assert.deepEqual(shown(first), Array.from({ length: 44 }, (_, i) => 45 - i))
  const last = await click(53, title, 54)
  assert.deepEqual(shown(last), [1, 0])
  const short = await click(26, title)
  assert.deepEqual(shown(short), [9, 8, 7, 6, 5, 4, 3, 2, 1, 0])
  const roundTrip = await click(8, title, 54)
  assert.deepEqual(shown(roundTrip), [1, 0])
  await click(26, title)
  const third = await click(18, title)
  assert.deepEqual(shown(third), Array.from({ length: 12 }, (_, i) => 21 - i))
  const before = profile()
  tap(first, 0)
  tap(last, 0)
  tap({ id: third.id, revision: 0 }, 0)
  tap({ id: third.id, revision: third.revision + 1 }, 21)
  await sleep(250)
  assert.deepEqual(profile(), before)
  const paid = await twice(0, '已领取「物资 21」', title, 0, 0, 27)
  assert.equal(profile().money, 150031)
  assert.deepEqual(profile().mail.filter(m => m.claimed).map(m => m.id), ['fixture-21'])
  assert.deepEqual(profile().stash, [parcel])
  assert.equal(shown(paid)[0], 21)
  await twice(0, '邮件已删除', title, 1, 0, 27)
  assert.equal(profile().mail.length, 45)
  assert.equal(profile().money, 150031)
  await twice(21, '已领取 45 封邮件', title, 0, 0, 27)
  const balance = 150000 + mail.reduce((sum, m) => sum + m.money, 0)
  assert.equal(profile().money, balance)
  assert(profile().mail.every(m => m.claimed && m.id === 'fixture-' + m.future.i))
  const empty = await twice(23, '已删除 45 封', title, 0, 0, 27)
  assert.equal(text(empty.slots[4].customName), '没有系统邮件')
  assert(!empty.slots[18] && !empty.slots[26])
  assert.deepEqual(profile().mail, [])
  assert.deepEqual(profile().stash, [parcel])
  console.log('PASS 46 distinct letters, both page sizes, anchor round trip, stale mail, one claim, Shift delete and claim all')

  const stash = await click(19, '仓库')
  assert.equal(stash.slots[8].count, 6)
  const compact = await open('trader', shop, 27)
  assert.equal(compact.slots[8].count, 6)
  const catalogue = await click(19, shop)
  const stock = p => p.slots.slice(0, 15).filter((item, i) => i % 9 < 6 && item).map(model)
  assert.equal(stock(catalogue).length, 12)
  const tail = await click(17, shop)
  assert(stock(tail).length > 0)
  const full = await click(8, shop, 54)
  assert.deepEqual([...stock(catalogue), ...stock(tail)], full.slots.slice(0, 17).filter(Boolean).map(model))
  const back = await click(26, shop)
  assert.deepEqual(stock(back), stock(tail))
  tap(catalogue, 0)
  tap(full, 0)
  await sleep(220)
  assert.equal(profile().money, balance)
  const amount = Number(text(back.slots[0].customLore[0]).match(/×(\d+)/)[1])
  const cost = Number(text(back.slots[0].customLore[0]).split('◈')[1].replaceAll(',', ''))
  const id = model(back.slots[0]).split(':')[1]
  const next = await twice(0, '已购买', shop, 0, 0, 27)
  assert.equal(model(next.slots[0]), model(back.slots[0]))
  assert.equal(profile().money, balance - cost)
  assert.equal(Object.values(profile().loadout).filter(i => i.id === id).reduce((n, i) => n + i.amount, 0), amount)
  const meds = await click(23, '商人 · 医疗')
  assert.equal(model(meds.slots[0]), 'craftov:bandage')
  const after = await twice(0, '已购买', '商人 · 医疗', 0, 1, 27)
  const lower = after.slots.findIndex((i, slot) => slot >= 27 && model(i) === 'craftov:bandage')
  assert(lower >= 27)
  assert.equal(profile().money, balance - cost - 2760)
  const mark = bot.lines.length
  tap(after, lower)
  await message('商人收购价', mark)
  await twice(lower, '已出售', shop, 1, 0, 27)
  assert.equal(profile().money, balance - cost - 2760 + 1320)
  const service = await click(26, '商人 · 服务')
  for (const i of [1, 3, 5, 10, 12, 14]) assert(service.slots[i])
  await click(3, title)
  await click(8, title, 54)
  const saved = profile()
  await click(26, title)
  await click(8, title, 54)
  await stop()
  await start()
  await open('trader', shop, 27)
  await open('mail', title, 27)
  assert.deepEqual(profile(), saved)
  await stop()
  assert.deepEqual(saved.stash, [parcel])
  console.log('PASS full catalogue, last page purchase, stack purchase, lower sale, services, shared preference and reset on server restart')
}

async function reusedWindows () {
  await stop()
  seed({ money: 150000, stash: [{ id: 'tape', amount: 1 }], mail: [
    { id: 'late', time: Date.now(), title: '回执', body: '测试', money: 350, items: [], claimed: false }
  ] })
  await start()
  // Set the preference before capturing the first ID so exactly 127 opens follow it.
  await openStandard('trader', '商人')
  for (const mail of [true, false]) {
    const old = await open('stash', '仓库')
    assert(Number.isInteger(old.revision))
    let panel = await open('trader', '商人')
    for (let i = 1; i < 126; i++) {
      tap(panel, 50)
      panel = await pageAfter(panel, '商人')
    }
    if (mail) panel = await open('mail', '系统邮件')
    else {
      tap(panel, 50)
      panel = await pageAfter(panel, '商人 · 医疗')
    }
    const slot = mail ? 0 : slotOf(panel, 'bandage')
    const before = profile()
    await rejectReplayed(old, panel, slot)
    await twice(slot, mail ? '已领取「回执」' : '已购买', mail ? '系统邮件' : '商人')
    assert.equal(profile().money, before.money + (mail ? 350 : -920))
    if (mail) assert.equal(profile().mail[0].claimed, true)
    console.log('PASS recycled stash to', mail ? 'mail' : 'shop', old.id, old.revision, panel.revision, 'one current edit')
  }
  await stop()
  await start()
  assert.equal(profile().money, 150000 - 920 + 350)
  assert.equal(profile().mail[0].claimed, true)
  await stop()
  console.log('PASS one purchase and one claim after reconnect')
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use an independent worktree')
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/trader-'))
  console.log('Isolated Minestom', port, cwd, username)
  await start()
  if (process.argv.includes('--letters')) return letters()
  if (process.argv.includes('--compact')) return compactWindows()
  if (process.argv.includes('--reused')) return reusedWindows()
  if (process.argv.includes('--armor')) return armorService()
  await shopping()
  await letters()
  await supplies()
  await failedSave()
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
