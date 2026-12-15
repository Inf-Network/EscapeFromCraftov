// node tools/minestom/trader-test.js after :platform:minestom:installDist.
// Use local exported templates. Fixtures are only written while the private server is stopped.
const assert = require('node:assert/strict')
const { spawn } = require('node:child_process')
const { randomBytes } = require('node:crypto')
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
assert([26210, 26223, 26290].includes(port))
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

async function start () {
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
  assert(Number.isInteger(page.revision), 'missing window revision')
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

async function shopping () {
  const first = profile()
  assert.equal(first.money, 150000)
  await command('kit', '战备值超过')
  assert.deepEqual(profile(), first)
  const home = await open('trader', '商人')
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
  const mail = await open('mail', '系统邮件 · 未读 3')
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
  await open('mail', '系统邮件 · 未读 1')
  from = bot.lines.length
  await bot.clickWindow(0, 0, 0)
  await message('邮件已读', from)
  assert.deepEqual(profile(), afterRead)
  await twice(50, '已删除 2 封', '系统邮件 · 未读 1')
  assert.deepEqual(profile().mail.map(m => m.id), ['blocked'])
  console.log('PASS plain mail, nested parcel, full stash rejection, read-only replay after restart')

  // Give the unknown items plenty of room so only catalog validation can reject them.
  await stop()
  const missing = { id: 'retired_reward', amount: 2, futureField: { opaque: true } }
  seed({ stash: [], stashCapacity: 120, mail: [
    letter('nested', 1000, [{ id: 'pack_1', amount: 1, contents: [{ id: 'rig_1', amount: 1, contents: [missing] }] }]),
    letter('unknown', 500, [{ id: 'bandage', amount: 1 }, missing])
  ] })
  await start()
  const invalid = profile()
  await open('mail', '系统邮件 · 未读 2')
  for (const slot of [0, 1, 48]) {
    const mark = bot.lines.length
    await bot.clickWindow(slot, 0, 0)
    await message('邮件附件异常', mark)
    assert.deepEqual(profile(), invalid, 'unknown attachment changed the original profile')
  }
  await stop()
  await start()
  assert.deepEqual(profile(), invalid, 'unknown attachments must survive a restart')
  console.log('PASS unknown and nested unknown rewards rejected without consuming either letter')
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
  const page = await open('trader', '商人')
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
  const home = await open('trader', '商人')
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
    const home = await open('trader', '商人')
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

async function reusedWindows () {
  await stop()
  seed({ money: 150000, stash: [{ id: 'tape', amount: 1 }], mail: [
    { id: 'late', time: Date.now(), title: '回执', body: '测试', money: 350, items: [], claimed: false }
  ] })
  await start()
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
    assert.equal(panel.id, old.id, 'the fixture must actually recycle the stash window id')
    const slot = mail ? 0 : slotOf(panel, 'bandage')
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
    await twice(slot, mail ? '已领取「回执」' : '已购买', mail ? '系统邮件' : '商人')
    assert.equal(profile().money, before.money + (mail ? 350 : -920))
    if (mail) assert.equal(profile().mail[0].claimed, true)
    console.log('PASS recycled stash to', mail ? 'mail' : 'shop', old.id, old.revision, fresh, 'one current edit')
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
