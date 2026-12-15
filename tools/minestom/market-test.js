// Run after :platform:minestom:installDist in the market worktree. Only this child owns the fixture.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { randomBytes, randomUUID } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const simplify = fromBot('prismarine-nbt').simplify
assert(process.argv.length === 2 || (process.argv.length === 3 && ['--search', '--condition', '--compact', '--stash', '--short-stash', '--notices'].includes(process.argv[2])),
  'Use market-test.js [--search | --condition | --compact | --stash | --short-stash | --notices]')
const search = process.argv.includes('--search')
const condition = process.argv.includes('--condition')
const compact = process.argv.includes('--compact')
const shortStash = process.argv.includes('--short-stash')
const direct = process.argv.includes('--stash')
const port = Number(process.env.PORT ?? (shortStash ? 26984 : direct ? 26938 : compact ? 26911 : condition ? 26669 : search ? 26294 : 26221))
assert(Number.isInteger(port) && ([26221, 26294, 26938, 26984].includes(port) || (port >= 26666 && port <= 26679) || (port >= 26911 && port <= 26915)))
const modelPack = require('./model-pack')(port)
const tag = 'Mx' + randomBytes(4).toString('hex')
const bots = new Set()
let server, cwd, interrupted

async function wait (check, what, timeout = 15000) {
  const until = Date.now() + timeout
  while (true) {
    if (interrupted || server.error) throw interrupted || server.error
    if (!server.stopping && server.closed) throw Error('Unexpected server exit')
    const result = check()
    if (result) return result
    if (Date.now() > until) throw Error(`Timeout waiting for ${what}`)
    await sleep(25)
  }
}

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

async function start () {
  assert.deepEqual(listener(), [], 'Loopback port is busy')
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
    JAVA_OPTS: '-Djava.awt.headless=true', CRAFTOV_CONTENT: path.join(root, 'build/world-content'),
    ...modelPack.env,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '1'
  } })
  const run = { child, log: '' }
  server = run
  child.once('error', error => { run.error = error })
  child.once('close', () => { run.closed = true })
  child.stdin.on('error', error => { run.error = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => { run.log = (run.log + text).slice(-12000) })
  }
  await wait(() => run.log.includes(`127.0.0.1:${port} maps=`), 'own listener', 45000)
}

async function stop () {
  server.stopping = true
  server.child.stdin.write('stop\n')
  await wait(() => server.closed && !bots.size, 'shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
}

async function login (suffix) {
  assert.deepEqual(listener(), [`p${server.child.pid}`, `n127.0.0.1:${port}`])
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, username: tag + suffix, version: '1.21.11',
    auth: 'offline', viewDistance: 'tiny', logErrors: false })
  const modelsReady = modelPack.attach(bot)
  bots.add(bot)
  bot.lines = []
  bot.pages = new WeakSet()
  bot.dialogs = []
  bot.on('windowOpen', page => bot.pages.add(page))
  bot._client.on('window_items', packet => {
    const window = bot.currentWindow
    if (window && window.id === packet.windowId) {
      window.revision = packet.stateId
      window.syncs = (window.syncs || 0) + 1
    }
  })
  bot._client.on('show_dialog', packet => bot.dialogs.push(simplify(packet.dialog.data)))
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.once('end', () => bots.delete(bot))
  bot.on('error', error => { bot.failure = error })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  await message(bot, '独立测试档案', 0)
  await wait(modelsReady, 'Craftov pack and inventory projection')
  assert.match(bot._client.uuid, /^[a-f0-9-]{36}$/i)
  bot.file = path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')
  return bot
}

const profile = bot => JSON.parse(fs.readFileSync(bot.file, 'utf8'))
const book = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/market.json'), 'utf8'))
const listing = () => Object.values(book().listings)[0]
const model = item => item?.componentMap.get('item_model')?.data
const valid = (bot, check) => { if (bot.failure) throw bot.failure; return check() }
const message = (bot, value, from) => wait(() => valid(bot, () => bot.lines.slice(from).some(line => line.includes(value))), value)
function ask (bot, command, value) {
  const from = bot.lines.length
  bot.chat('/cv market ' + command)
  return message(bot, value, from)
}
async function page (bot, act, label) {
  const old = bot.currentWindow
  act()
  const current = await wait(() => valid(bot, () => bot.currentWindow !== old && bot.pages.has(bot.currentWindow) && bot.currentWindow), label)
  assert(JSON.stringify(current.title).includes(label), JSON.stringify(current.title))
  return current
}
function click (bot, window, slot) {
  assert(Number.isInteger(window.revision))
  bot._client.write('window_click', { windowId: window.id, stateId: window.revision, slot, mouseButton: 0, mode: 0,
    changedSlots: [], cursorItem: null })
}
async function panel (bot, command, title) { return page(bot, () => bot.chat('/cv market ' + command), title) }
async function pick (bot, slot, title) { return page(bot, () => click(bot, bot.currentWindow, slot), title) }

function seed (bot, stash, level = 5) {
  assert(server.closed)
  const fixture = { ...profile(bot), level, money: 10000, stash, extra: { retained: true } }
  fs.writeFileSync(bot.file, JSON.stringify(fixture))
}

// The 1.21.11 client frames anonymous NBT with a byte length. This bot version still
// models the field as an optional tag, so use the game's framing for this one action.
function respond (bot, dialog, keyword) {
  const nbt = fromBot('prismarine-nbt')
  const action = keyword === undefined ? dialog.exit_action.action : dialog.actions[0].action
  const id = Buffer.from(action.id)
  const data = { page: nbt.string((action.additions || action.payload).page) }
  if (keyword !== undefined) data.keyword = typeof keyword === 'string' ? nbt.string(keyword) : keyword
  const named = nbt.writeUncompressed(nbt.comp(data))
  const tag = Buffer.concat([named.subarray(0, 1), named.subarray(3)])
  assert(id.length < 128 && tag.length < 16384)
  const length = tag.length < 128 ? [tag.length] : [(tag.length & 127) | 128, tag.length >> 7]
  bot._client.writeRaw(Buffer.concat([Buffer.from([0x41, id.length]), id, Buffer.from(length), tag]))
}

async function prompt (bot, initial = '') {
  const old = bot.currentWindow
  const start = bot.dialogs.length
  const searchSlot = old.inventoryStart - 13
  click(bot, old, searchSlot)
  click(bot, old, searchSlot)
  const dialog = await wait(() => valid(bot, () => bot.dialogs[start]), 'market search input')
  assert.equal(dialog.title, '交易行搜索', JSON.stringify(dialog))
  assert.equal(dialog.inputs[0].key, 'keyword', JSON.stringify(dialog))
  assert.equal(dialog.inputs[0].initial || '', initial)
  assert.equal(dialog.actions[0].action.type, 'minecraft:dynamic/custom')
  assert.equal(dialog.exit_action.label, '返回')
  assert(dialog.actions[0].action.additions.page)
  assert.equal(dialog.actions[0].action.additions.page, dialog.exit_action.action.payload.page)
  assert(!bot.currentWindow)
  return dialog
}

async function searchWindows () {
  // Generate enough distinct IDs for a filtered second page, without trading or using real data.
  const dir = path.join(cwd, 'minestom-data')
  fs.mkdirSync(dir)
  const file = path.join(dir, 'market.json')
  const items = fs.readFileSync(path.join(root, 'src/main/resources/items.yml'), 'utf8')
  const listings = {}
  const seller = randomUUID()
  const created = Date.now()
  for (const [, id] of items.matchAll(/^  ([a-z0-9_]+):/gm)) {
    if (!id.includes('e') && id !== 'gold_bar') continue
    listings[id] = { id, seller, sellerName: 'Fixture', item: { id, amount: 1 }, price: 99999999, created, expires: created + 3600000 }
  }
  fs.writeFileSync(file, JSON.stringify({ revision: 1, listings }))
  await start()
  let buyer = await login('Q')
  const other = await login('O')
  const opens = []
  buyer.on('windowOpen', window => opens.push(window))
  await panel(buyer, 'browse', '全部')
  const first = await prompt(buyer)
  await panel(other, 'mine', '我的上架')
  const foreign = await prompt(other)
  respond(other, first, '金条')
  await page(other, () => respond(other, foreign), '我的上架')
  const count = opens.length
  const chinese = await page(buyer, () => {
    respond(buyer, first, '　螺丝钉盒 ')
    respond(buyer, first, '金条')
    respond(buyer, first)
  }, '螺丝钉盒')
  assert.equal(model(chinese.slots[0]), 'craftov:screws')
  const second = await prompt(buyer, '螺丝钉盒')
  assert.equal(opens.length, count + 1)
  assert.notEqual(first.actions[0].action.additions.page, second.actions[0].action.additions.page)
  respond(buyer, first, '金条')
  await page(buyer, () => respond(buyer, second), '螺丝钉盒')
  const third = await prompt(buyer, '螺丝钉盒')
  respond(buyer, second, '金条')
  const result = await page(buyer, () => respond(buyer, third, 'GOLD_BAR'), 'gold_bar')
  assert.equal(model(result.slots[0]), 'craftov:gold_bar')
  await pick(buyer, 0, '金条')
  await pick(buyer, 42, 'gold_bar')
  console.log('PASS native input, non-ASCII, trimmed keyword, ID case, foreign clicks, repeat and stale replies')

  const rows = window => window.slots.slice(0, 36).map(model)
  const commandPage = await panel(buyer, 'search E', '交易行 · e')
  const filter = await prompt(buyer, 'e')
  const typed = await page(buyer, () => respond(buyer, filter, 'E'), '交易行 · e')
  assert.deepEqual(rows(typed), rows(commandPage))
  const two = await pick(buyer, 44, '交易行 · e')
  assert(two.slots[0] && two.slots[36])
  const cancel = await prompt(buyer, 'e')
  const restored = await page(buyer, () => respond(buyer, cancel), '交易行 · e')
  assert.deepEqual(rows(restored), rows(two))
  await pick(buyer, 36, '交易行 · e')
  const empty = await prompt(buyer, 'e')
  await page(buyer, () => respond(buyer, empty, '　 '), '全部')
  await pick(buyer, 51, '物资')
  const category = await prompt(buyer)
  await page(buyer, () => respond(buyer, category), '物资')
  const none = await prompt(buyer)
  const noHits = await page(buyer, () => respond(buyer, none, '冰湖 星光'), '冰湖 星光')
  assert(!noHits.slots[0] && noHits.slots[22])
  for (const invalid of ['雪'.repeat(33), 'a\nb', fromBot('prismarine-nbt').int(7)]) {
    const bad = await prompt(buyer, '冰湖 星光')
    await page(buyer, () => respond(buyer, bad, invalid), '冰湖 星光')
  }
  console.log('PASS pagination, category return, blank query, no matches, oversize and malformed input')

  const old = await prompt(buyer, '冰湖 星光')
  await panel(buyer, 'mine', '我的上架')
  buyer.closeWindow(buyer.currentWindow)
  const mark = opens.length
  respond(buyer, old, '金条')
  await ask(buyer, 'help', '/cv market list')
  assert.equal(opens.length, mark)
  await panel(buyer, 'browse', '全部')
  const replaced = await prompt(buyer)
  const dialogs = buyer.dialogs.length
  buyer.chat('/cv')
  const home = await wait(() => buyer.dialogs[dialogs], 'terminal replaces input')
  respond(buyer, replaced, '金条')
  const market = home.actions.find(item => item.label === '交易行').action.command
  await page(buyer, () => buyer.chat(market), '全部')
  const queue = await prompt(buyer)
  const from = buyer.lines.length
  buyer.chat('/cv queue proving NORMAL')
  await message(buyer, '已加入匹配', from)
  respond(buyer, queue, '金条')
  await ask(buyer, 'browse', '交易行只在大厅')
  buyer.chat('/cv cancel')
  await message(buyer, '已取消匹配', from)
  assert(!buyer.currentWindow)
  await panel(buyer, 'mine', '我的上架')
  const waiting = buyer.lines.length
  other.chat('/party invite ' + buyer.username)
  await message(buyer, '邀请你加入小队', waiting)
  buyer.chat('/party accept')
  await message(buyer, '已加入小队', waiting)
  await panel(buyer, 'browse', '全部')
  const memberSearch = await prompt(buyer)
  let closed = 0
  buyer._client.on('clear_dialog', () => { closed++ })
  other.chat('/cv queue proving NORMAL')
  await message(buyer, '已加入匹配', waiting)
  assert.equal(closed, 1, 'leader signup must close the member search on the client')
  other.chat('/cv cancel')
  await message(buyer, '已取消匹配', waiting)
  const beforeReturn = opens.length
  respond(buyer, memberSearch, '金条')
  await ask(buyer, 'help', '/cv market list')
  assert.equal(opens.length, beforeReturn)
  buyer.chat('/party leave')
  await message(buyer, '你已离开小队', waiting)
  await panel(buyer, 'mine', '我的上架')
  console.log('PASS leader signup closes the member search, cancellation ignores the old response')
  const disconnect = await prompt(buyer)
  buyer.quit()
  await wait(() => !bots.has(buyer), 'logout with pending input')
  await sleep(350)
  buyer = await login('Q')
  await panel(buyer, 'mine', '我的上架')
  const live = await prompt(buyer)
  respond(buyer, disconnect, '金条')
  await page(buyer, () => respond(buyer, live), '我的上架')
  assert.equal(book().revision, 1)
  await stop()
  fs.unlinkSync(file)
  console.log('PASS replacement, queue exclusion, reconnect and unchanged market')
}

function tooltip (window, slot, ...expected) {
  const item = window.slots[slot]
  const lines = [item.componentMap.get('custom_name').data, ...(item.componentMap.get('lore')?.data ?? [])].map(modelPack.text)
  for (const line of expected) assert(lines.includes(line), `slot ${slot} missing ${line} in ${JSON.stringify(lines)}`)
  return lines
}

async function shortStashWindows () {
  const worn = { id: 'helmet_2', amount: 1, dura: 10.5, future: { serial: 39 } }
  const other = { ...worn, dura: 13.5, future: { serial: 40 } }
  const full = Array.from({ length: 24 }, (_, i) => ({ ...worn, dura: 30, future: { serial: i } }))
  const tape = { id: 'tape', amount: 2 }
  const stock = [tape, worn, other, ...full]
  await start()
  const first = await login('S'), second = await login('B')
  await stop()
  seed(first, stock)
  seed(second, [])
  await start()
  let seller = await login('S')
  const buyer = await login('B')
  const stash = bot => page(bot, () => bot.chat('/cv stash'), '仓库')
  const press = (window, slot, mode = 0, mouseButton = 0) => seller._client.write('window_click', {
    windowId: window.id, stateId: window.revision, slot, mouseButton, mode, changedSlots: [], cursorItem: null
  })
  const shortcut = (window, slot) => press(window, slot, 2, 40)
  const move = (slot, label = '仓库') => pick(seller, slot, label)
  const standard = await stash(seller)
  assert.equal(standard.inventoryStart, 54)
  tooltip(standard, 25, '切换为三行 · 紧凑')
  const small = await page(seller, () => { click(seller, standard, 25); click(seller, standard, 25) }, '全部 1/3')
  assert.equal(small.inventoryStart, 27)
  assert(small.revision > 0)
  tooltip(small, 8, '切换为六行 · 标准')
  tooltip(small, 22, '仓库总价值 ◈151,500')
  assert.equal((await stash(buyer)).inventoryStart, 54)
  const initial = profile(seller)
  const chooser = await move(17, '仓库分类')
  for (const slot of [0, 6, 17, 21, 27, 54]) shortcut(chooser, slot)
  press(chooser, 0, 1)
  press(chooser, 54)
  await sleep(200)
  assert(seller.currentWindow === chooser)
  assert.deepEqual(profile(seller), initial)
  await move(3, '防具 1/3')
  await move(19, '防具 1/3')
  await move(26, '防具 2/3')
  await move(8, '仓库')
  await move(25, '防具 2/3')
  const third = await move(26, '防具 3/3')
  tooltip(third, 0, '耐久 13.5/30')
  tooltip(third, 1, '耐久 10.5/30')
  tooltip(third, 22, '仓库总价值 ◈151,500')
  const price = await page(seller, () => { shortcut(third, 1); shortcut(third, 0) }, '整组定价')
  assert.equal(price.inventoryStart, 54, 'independent market preference')
  tooltip(price, 26, '耐久 10.5/30', '整组 ◈2,614')
  await move(43, '整组定价')
  const back = await move(15, '防具 3/3')
  tooltip(back, 1, '耐久 10.5/30')
  assert.deepEqual(profile(seller), initial)
  const listingPage = await page(seller, () => shortcut(back, 1), '整组定价')
  const after = await page(seller, () => { click(seller, listingPage, 8); click(seller, listingPage, 8) }, '防具 3/3')
  tooltip(after, 22, '仓库总价值 ◈148,425')
  assert(!after.slots[1])
  assert.deepEqual(listing().item, worn)
  assert.equal(profile(seller).money, 9948)
  assert.deepEqual(profile(seller).stash, [tape, other, ...full])
  await ask(buyer, 'buy ' + listing().id, '购入')
  await wait(() => !seller.currentWindow, 'closing the old seller view')
  assert.deepEqual(profile(buyer).stash, [worn])
  assert.equal(profile(seller).money, 12431)
  assert.equal(profile(buyer).money, 7386)
  console.log('PASS short stash filters, anchor, independent preferences, F return, one listing and one purchase')

  const before = profile(seller), orders = book()
  const original = await stash(seller)
  assert.equal(original.inventoryStart, 27)
  // Force the same window ID on the other layout. The old button at 25 is now a switch.
  let current = original
  for (let i = 0; i < 130; i++) {
    current = await move(current.inventoryStart === 27 ? 8 : 25)
    if (current.id === original.id) break
  }
  assert.equal(current.id, original.id)
  assert.equal(current.inventoryStart, 54)
  assert.notEqual(current.revision, original.revision)
  for (const stale of [original, { id: current.id, revision: 0 }]) {
    const syncs = current.syncs
    press(stale, 9)
    press(stale, 25)
    shortcut(stale, 10)
    press(stale, 54)
    await wait(() => current.syncs > syncs, 'stale compact resync')
    await sleep(180)
    assert(seller.currentWindow === current)
    assert.deepEqual(profile(seller), before)
    assert.deepEqual(book(), orders)
  }
  await move(25)
  seller.quit()
  await wait(() => !bots.has(seller), 'seller logout')
  seller = await login('S')
  assert.equal((await stash(seller)).inventoryStart, 54)
  await stop()
  assert.deepEqual(profile(seller).stash, before.stash)
  assert.deepEqual(profile(buyer).stash, [worn])
  assert.deepEqual(book(), orders)
  console.log(`PASS cross-layout ID ${original.id}, states ${original.revision}/${current.revision}, zero replay and reconnect`)
}

async function stashWindows () {
  const worn = { id: 'helmet_2', amount: 1, dura: 10.5, future: { serial: 39 } }
  const other = { ...worn, dura: 13.5, future: { serial: 40 } }
  const full = Array.from({ length: 24 }, (_, i) => ({ id: 'helmet_2', amount: 1, dura: 30, future: { serial: i } }))
  const supplies = { id: 'tape', amount: 2 }
  const kit = { id: 'battery', amount: 1, kit: true }
  const stock = [supplies, worn, other, ...full, kit]
  await start()
  const first = await login('S'), second = await login('B')
  await stop()
  seed(first, stock)
  seed(second, [])
  await start()
  const seller = await login('S'), buyer = await login('B')
  const shortcut = (window, slot) => seller._client.write('window_click', {
    windowId: window.id, stateId: window.revision, slot, mouseButton: 40, mode: 2, changedSlots: [], cursorItem: null
  })
  const initial = await page(seller, () => seller.chat('/cv stash'), '仓库')
  const category = await pick(seller, 3, '仓库')
  const ordered = await pick(seller, 46, '仓库')
  const secondPage = await pick(seller, 53, '仓库')
  for (const window of [initial, category, ordered, secondPage]) {
    tooltip(window, 49, '仓库总价值 ◈151,880')
    assert(modelPack.text(window.title).endsWith(' · ◈15.19万'))
  }
  function checkPage (window) {
    tooltip(window, 45, '上一页')
    tooltip(window, 46, '排序 · 价值')
    tooltip(window, 9, '耐久 13.5/30')
    assert(!window.slots[11])
  }
  checkPage(secondPage)
  tooltip(secondPage, 10, '耐久 10.5/30')
  assert(JSON.stringify(secondPage.slots[10].componentMap.get('lore')).includes('key.swapOffhand'))
  for (const old of [initial, category, ordered, { id: secondPage.id, revision: secondPage.revision + 1 }]) shortcut(old, 10)
  for (const slot of [3, 15, 48, 54]) shortcut(secondPage, slot)
  await sleep(200)
  assert(seller.currentWindow === secondPage)
  const normal = await page(seller, () => { shortcut(secondPage, 10); shortcut(secondPage, 9) }, '整组定价')
  tooltip(normal, 26, '耐久 10.5/30', '整组 ◈2,614', '上架手续费 ◈52')
  const small = await pick(seller, 43, '整组定价')
  assert.equal(small.inventoryStart, 27)
  const dearer = await pick(seller, 7, '整组定价')
  tooltip(dearer, 8, '耐久 10.5/30', '整组 ◈2,875', '上架手续费 ◈58')
  const search = await prompt(seller)
  const resumed = await page(seller, () => respond(seller, search), '整组定价')
  assert.deepEqual(tooltip(resumed, 8), tooltip(dearer, 8))
  const back = await pick(seller, 15, '仓库')
  checkPage(back)
  tooltip(back, 49, '仓库总价值 ◈151,880')
  assert.deepEqual(profile(seller).stash, stock)
  assert.equal(profile(seller).money, 10000)
  console.log('PASS category page two, sorted original record, compact quote, search and free return')

  const price = await page(seller, () => shortcut(back, 10), '整组定价')
  assert.equal(price.inventoryStart, 27)
  tooltip(price, 8, '耐久 10.5/30', '整组 ◈2,614', '上架手续费 ◈52')
  click(seller, resumed, 8)
  click(seller, { id: price.id, revision: price.revision + 1 }, 8)
  await sleep(200)
  assert(seller.currentWindow === price)
  assert.equal(profile(seller).money, 10000)
  const listed = await page(seller, () => { click(seller, price, 8); click(seller, price, 8) }, '仓库')
  checkPage(listed)
  tooltip(listed, 49, '仓库总价值 ◈148,805')
  assert(modelPack.text(listed.title).endsWith(' · ◈14.88万'))
  assert(!listed.slots[10])
  click(seller, price, 8)
  await sleep(180)
  assert.equal(Object.keys(book().listings).length, 1)
  assert.deepEqual(listing().item, worn)
  assert.deepEqual(profile(seller).stash, [supplies, other, ...full, kit])
  assert.equal(profile(seller).money, 9948)
  const entry = listing()
  await ask(buyer, 'buy ' + entry.id, '购入')
  await wait(() => !seller.currentWindow, 'seller projection refreshed after purchase')
  assert.equal(listing(), undefined)
  assert.equal(profile(seller).money, 9948 + 2483)
  assert.equal(profile(buyer).money, 10000 - 2614)
  assert.deepEqual(profile(buyer).stash, [worn])
  console.log('PASS stale confirmations and duplicate clicks, one fee and one tax, exact item including extension')
  const latest = await page(seller, () => seller.chat('/cv stash'), '仓库')
  tooltip(latest, 49, '仓库总价值 ◈148,805')
  const valuables = await pick(seller, 6, '仓库')
  tooltip(valuables, 49, '仓库总价值 ◈148,805')
  assert.equal(model(valuables.slots[10]), 'craftov:battery')
  const mark = seller.lines.length
  shortcut(valuables, 10)
  await message(seller, '无法上架', mark)
  assert(seller.currentWindow === valuables)
  const selected = await page(seller, () => seller._client.write('window_click', {
    windowId: valuables.id, stateId: valuables.revision, slot: 9, mouseButton: 0, mode: 1, changedSlots: [], cursorItem: null
  }), '仓库')
  const armed = await pick(seller, 48, '仓库')
  assert.notEqual(armed, selected)
  tooltip(armed, 48, '再点一次确认出售 · 1 件')
  const cancelled = await page(seller, () => shortcut(armed, 10), '仓库')
  tooltip(cancelled, 48, '出售所选 · 1 件')
  assert.equal(profile(seller).money, 9948 + 2483)
  const stack = await page(seller, () => shortcut(cancelled, 9), '整组定价')
  tooltip(stack, 8, '绝缘胶带 ×2')
  seller.closeWindow(stack)
  click(seller, stack, 8)
  shortcut(latest, 9)
  await sleep(200)
  assert(!seller.currentWindow)
  await stop()
  assert.equal(listing(), undefined)
  assert.deepEqual(profile(seller).stash, [supplies, other, ...full, kit])
  assert.equal(profile(seller).money + profile(buyer).money + 52 + 131, 20000)
  assert.deepEqual(profile(buyer).stash, [worn])
  console.log('PASS rejected kit, stack quote, close before confirm, durable item and currency totals')
}

async function helmetWindows () {
  const worn = { id: 'helmet_2', amount: 1, dura: 10.5 }
  const full = { ...worn, dura: 30 }
  const rare = { id: 'helmet_5', amount: 1, dura: 50 }
  await start()
  const first = await login('S'), second = await login('B'), third = await login('L')
  await stop()
  seed(first, [worn, full])
  seed(second, [])
  seed(third, [full, rare], 2)
  await start()
  const seller = await login('S'), buyer = await login('B'), low = await login('L')
  const stash = await panel(low, 'list', '从仓库上架')
  tooltip(stash, 0, '1 · 轻型战术头盔 ×1', '耐久 30/30')
  const denied = await pick(low, 1, '整组定价')
  for (const slot of [13, 26]) tooltip(denied, slot, '系统不收此物品', '未满 3 级，无法上架')
  click(low, denied, 20) // The unavailable system quote must not change the page or consume confirmation.
  const mark = low.lines.length
  await pick(low, 26, '我的上架')
  await message(low, '此物品仅能卖给玩家', mark)
  assert.equal(profile(low).money, 10000)
  assert.deepEqual(profile(low).stash, [full, rare])
  await pick(low, 40, '从仓库上架')
  const initial = await pick(low, 0, '整组定价')
  const lowRules = ['未满 3 级，仅系统可买', '系统最高收购价 ◈4,200']
  for (const slot of [13, 26]) tooltip(initial, slot, ...lowRules, '上架满 45 秒后随机收购')
  const raised = await pick(low, 16, '整组定价')
  const warning = '超出系统价，升级前无法成交'
  for (const slot of [13, 26]) tooltip(raised, slot, ...lowRules, warning)
  tooltip(raised, 26, '确认上架', '耐久 30/30', '整组 ◈4,620', '上架手续费 ◈92', '税后入账 ◈4,389')
  const input = await prompt(low)
  const restored = await page(low, () => respond(low, input), '整组定价')
  respond(low, input, '金条')
  assert.deepEqual(tooltip(restored, 26), tooltip(raised, 26))
  const reset = await pick(low, 20, '整组定价')
  assert(!tooltip(reset, 26, ...lowRules, '整组 ◈4,200').includes(warning))
  const price = await pick(low, 16, '整组定价')
  const mine = await page(low, () => { click(low, initial, 26); click(low, price, 26); click(low, price, 26) }, '我的上架')
  assert.equal(listing().price, 4620)
  assert.equal(profile(low).money, 9908)
  await panel(buyer, 'search helmet_2', '交易行')
  const restricted = await pick(buyer, 0, '轻型战术头盔')
  tooltip(restricted, 0, '卖家等级不足 3 · 仅系统可买')
  await ask(buyer, 'buy ' + listing().id, '双方账号等级')
  await page(low, () => { click(low, mine, 0); click(low, mine, 0) }, '我的上架')
  assert.deepEqual(profile(low).mailbox, [full])
  assert.equal(profile(low).money, 9908)
  console.log('PASS level 2 warnings, no system offer, adjusted price, old prompt, listing fee and player exclusion')

  const stock = await panel(seller, 'list', '从仓库上架')
  tooltip(stock, 0, '耐久 10.5/30')
  tooltip(stock, 1, '耐久 30/30')
  const quote = await pick(seller, 0, '整组定价')
  tooltip(quote, 4, '轻型战术头盔 ×1', '耐久 10.5/30')
  tooltip(quote, 26, '耐久 10.5/30', '系统最高收购价 ◈2,153', '超出系统价，只能卖给玩家', '整组 ◈2,614')
  // Keep both offers at exactly the same price, above both system ceilings.
  await ask(seller, 'list 2 5000', '已上架')
  await ask(seller, 'list 1 5000', '已上架')
  const orders = Object.values(book().listings)
  assert.deepEqual(orders.map(l => l.item), [full, worn])
  assert.equal(profile(seller).money, 9800)
  const own = await panel(seller, 'mine', '我的上架')
  const group = await panel(buyer, 'search helmet_2', 'helmet_2')
  tooltip(group, 0, '在售 2 组', '最低单价 ◈5,000')
  const offers = await pick(buyer, 0, '轻型战术头盔')
  for (const [i, order] of orders.entries()) {
    const wear = `耐久 ${order.item.dura}/30`
    tooltip(own, i, wear, '点击撤单 · 手续费不退')
    const lines = tooltip(offers, i, wear, '轻型战术头盔 ×1', '整组 ◈5,000', '单价 ◈5,000', '点击购买 · 双方等级需达到 3')
    assert.equal(model(offers.slots[i]), 'craftov:helmet_2')
    assert.equal(lines.slice(-2).join('').replace(/挂单|\s/g, ''), order.id)
  }
  const used = await page(buyer, () => { click(buyer, offers, 0); click(buyer, offers, 0) }, '全部')
  assert.deepEqual(profile(buyer).stash, [full])
  assert.equal(profile(buyer).money, 5000)
  assert.equal(profile(seller).money, 14550)
  assert.equal(profile(seller).stats.market_sales, 1)
  assert.equal(listing().id, orders[1].id)
  assert.deepEqual(listing().item, worn)
  console.log('PASS same-price 10.5/30 and 30/30 helmets, correct purchase, duplicate click, fee and tax')

  // Reuse the exact window number with the worn helmet now in the first slot.
  let current = used
  for (let i = 0; i < 125; i++) current = await pick(buyer, 49, '头盔')
  current = await pick(buyer, 0, '轻型战术头盔')
  assert.equal(current.id, offers.id)
  tooltip(current, 0, '耐久 10.5/30')
  const revision = current.revision
  for (const stale of [offers, { id: current.id, revision: 0 }]) {
    const syncs = current.syncs
    click(buyer, stale, 0)
    await wait(() => current.syncs > syncs || buyer.currentWindow !== current, 'old window resync')
    await sleep(300) // The inventory resync can precede the deferred purchase.
    assert.equal(profile(buyer).money, 5000, 'replayed click bought the remaining helmet')
    assert(buyer.currentWindow === current)
    assert.equal(current.revision, revision)
    assert(revision > 0 && revision !== offers.revision)
  }
  await pick(buyer, 42, '头盔')
  await ask(seller, 'cancel ' + orders[1].id, '已下架')
  await stop()
  assert.deepEqual(profile(seller).mailbox, [worn])
  assert.deepEqual(profile(buyer).stash, [full])
  assert.equal(profile(seller).money, 14550)
  assert.equal(listing(), undefined)
  console.log(`PASS reused window ${offers.id} states ${offers.revision}/${current.revision}, current return and single cancellation`)
}

async function compactWindows () {
  await start()
  const a = await login('S'), b = await login('B'), filler = await login('F')
  await stop()
  const backups = path.join(cwd, 'minestom-data/backups')
  const priorBackups = new Set(fs.readdirSync(backups))
  const worn = { id: 'helmet_2', amount: 1, dura: 10.5, future: { n: 37 } }
  const stock = Array.from({ length: 36 }, (_, i) => ({ id: 'tape', amount: 1, future: { n: i } }))
  seed(a, [...stock, worn])
  seed(b, [])
  seed(filler, [])
  const listings = {}
  const created = Date.now(), expires = created + 3600000
  const items = fs.readFileSync(path.join(root, 'src/main/resources/items.yml'), 'utf8')
  for (const [, id] of items.matchAll(/^  ([a-z0-9_]+):/gm)) {
    // The market automatically withdraws untradeable cosmetics for existing sellers.
    if (!id.includes('e') || id.startsWith('helmet_') || id.startsWith('knife_')) continue
    listings[id] = { id, seller: filler._client.uuid, sellerName: filler.username,
      item: { id, amount: 1 }, price: 99999999, created, expires }
  }
  for (let i = 0; i < 10; i++) {
    const id = 'helmet' + i
    listings[id] = { id, seller: a._client.uuid, sellerName: a.username,
      item: { id: 'helmet_2', amount: 1, dura: 20 + i, future: { n: i } }, price: 4500 + i, created, expires }
  }
  fs.writeFileSync(path.join(cwd, 'minestom-data/market.json'), JSON.stringify({ revision: 1, listings }))
  await start()
  const seller = await login('S')
  let buyer = await login('B')
  const initialBook = book()
  const rows = (window, count) => {
    assert.equal(window.inventoryStart, count * 9)
    assert.equal(window.slots[count * 9 - 11].count, count === 3 ? 6 : 3)
    return window
  }
  const toggle = async (bot, label) => {
    const old = bot.currentWindow
    return rows(await page(bot, () => {
      click(bot, old, old.inventoryStart - 11)
      click(bot, old, old.inventoryStart - 11)
    }, label), old.inventoryStart === 54 ? 3 : 6)
  }
  const unchanged = async (bot, old, slot) => {
    const page = bot.currentWindow, before = book(), saved = profile(bot)
    click(bot, old, slot)
    await sleep(170)
    assert.equal(bot.currentWindow, page)
    assert.deepEqual(book(), before)
    assert.deepEqual(profile(bot), saved)
  }
  const home = rows(await panel(buyer, 'search e', '交易行 · e'), 6)
  const second = await pick(buyer, 44, '交易行 · e')
  const short = await toggle(buyer, '交易行 · e')
  assert.equal(model(short.slots[0]), model(second.slots[0]))
  assert(model(short.slots[0]))
  assert.equal(rows(await panel(seller, 'browse', '全部'), 6).inventoryStart, home.inventoryStart)
  const prior = await pick(buyer, 9, '交易行 · e')
  assert.equal(model(prior.slots[0]), model(home.slots[27]))
  const input = await prompt(buyer, 'e')
  const restored = await page(buyer, () => respond(buyer, input), '交易行 · e')
  assert.equal(model(restored.slots[0]), model(home.slots[27]))
  assert.equal(model((await toggle(buyer, '交易行 · e')).slots[0]), model(home.slots[0]))
  assert.equal(model((await toggle(buyer, '交易行 · e')).slots[0]), model(home.slots[27]))
  const another = await prompt(buyer, 'e')
  const empty = await page(buyer, () => respond(buyer, another, '没有这个商品'), '没有这个商品')
  tooltip(empty, 4, '暂无商品')
  for (const [i, label] of ['全部', '主装备', '弹药', '护甲', '头盔', '医疗', '物资', '收藏品'].entries()) {
    rows(await pick(buyer, 18 + i, label), 3)
  }
  await pick(buyer, 22, '头盔')
  await pick(buyer, 0, '轻型战术头盔')
  const offer2 = await pick(buyer, 17, '轻型战术头盔')
  tooltip(offer2, 0, '耐久 29/30')
  await toggle(buyer, '轻型战术头盔')
  const offerAgain = await toggle(buyer, '轻型战术头盔')
  tooltip(offerAgain, 0, '耐久 29/30')
  await unchanged(buyer, offer2, 0)
  await pick(buyer, 15, '头盔')
  assert.deepEqual(book(), initialBook)
  console.log('PASS six-row default, independent choices, absolute offsets, search cancel, categories and offer return')

  await toggle(seller, '全部')
  await pick(seller, 13, '从仓库上架')
  for (let i = 1; i < 5; i++) await pick(seller, 17, '从仓库上架')
  tooltip(seller.currentWindow, 0, '37 · 轻型战术头盔 ×1', '耐久 10.5/30')
  await pick(seller, 0, '整组定价')
  const changed = await pick(seller, 7, '整组定价')
  tooltip(changed, 8, '整组 ◈2,875', '上架手续费 ◈58', '耐久 10.5/30')
  const full = await toggle(seller, '整组定价')
  tooltip(full, 26, '整组 ◈2,875')
  await unchanged(seller, changed, 8)
  await toggle(seller, '整组定价')
  const query = await prompt(seller)
  const quote = await page(seller, () => respond(seller, query), '整组定价')
  tooltip(quote, 8, '整组 ◈2,875')
  const back = await pick(seller, 15, '从仓库上架')
  tooltip(back, 0, '37 · 轻型战术头盔 ×1')
  tooltip(await pick(seller, 0, '整组定价'), 4, '售价 ◈2,614')
  // Check both displays before a later preset can hide a broken adjustment.
  for (const [slot, price] of [
    [1, '2,353'], [2, '2,329'], [6, '2,352'], [7, '2,587'],
    [9, '2,153'], [10, '2,353'], [12, '3,137'], [11, '2,614'], [7, '2,875']
  ]) {
    const adjusted = await pick(seller, slot, '整组定价')
    tooltip(adjusted, 4, `售价 ◈${price}`)
    tooltip(adjusted, 8, `整组 ◈${price}`)
  }
  const send = seller.currentWindow
  tooltip(send, 8, '整组 ◈2,875', '税后入账 ◈2,731')
  const mine = rows(await page(seller, () => { click(seller, send, 8); click(seller, send, 8) }, '我的上架'), 3)
  assert.equal(profile(seller).money, 9942)
  assert.deepEqual(profile(seller).stash, stock)
  const added = Object.values(book().listings).find(l => !listings[l.id])
  assert.deepEqual(added.item, worn)
  assert.equal(added.price, 2875)
  await pick(seller, 17, '我的上架')
  tooltip(seller.currentWindow, 1, '耐久 29/30')
  await toggle(seller, '我的上架')
  await toggle(seller, '我的上架')
  tooltip(seller.currentWindow, 1, '耐久 29/30')
  await pick(seller, 9, '我的上架')
  await unchanged(seller, mine, 0)
  const cancel = seller.currentWindow
  const cancelled = await page(seller, () => { click(seller, cancel, 0); click(seller, cancel, 0) }, '我的上架')
  assert(!book().listings[added.id])
  assert.equal(profile(seller).money, 9942)
  assert.deepEqual(profile(seller).mailbox, [worn])
  await pick(seller, 15, '全部')
  await unchanged(seller, cancelled, 0)
  console.log('PASS stash page five, every price control, switching and search return, one fee and one cancellation')

  await panel(buyer, 'search helmet_2', 'helmet_2')
  await pick(buyer, 0, '轻型战术头盔')
  const order = await pick(buyer, 17, '轻型战术头盔')
  rows(await page(buyer, () => { click(buyer, order, 0); click(buyer, order, 0) }, '全部'), 3)
  assert.deepEqual(profile(buyer).stash, [listings.helmet9.item])
  assert.equal(profile(buyer).money, 5491)
  assert.equal(profile(seller).money, 9942 + 4509 - 225)
  assert.equal(profile(seller).stats.market_sales, 1)
  assert.equal(book().revision, initialBook.revision + 3)
  // Cycle IDs until a six-row listing occupies the exact ID of the old three-row purchase.
  await toggle(buyer, '全部')
  for (let i = 0; i < 124; i++) await pick(buyer, 49, '头盔')
  const recycled = rows(await pick(buyer, 0, '轻型战术头盔'), 6)
  assert.equal(recycled.id, order.id)
  assert.notEqual(recycled.revision, order.revision)
  await unchanged(buyer, order, 0)
  await unchanged(buyer, { id: order.id, revision: 0 }, 0)
  await pick(buyer, 42, '头盔')
  await toggle(buyer, '头盔')
  buyer.closeWindow(buyer.currentWindow)
  await sleep(160)
  rows(await panel(buyer, 'mine', '我的上架'), 3)
  buyer.quit()
  await wait(() => !bots.has(buyer), 'buyer logout')
  buyer = await login('B')
  rows(await panel(buyer, 'browse', '全部'), 6)
  assert.deepEqual(profile(buyer).stash, [listings.helmet9.item])
  assert.equal(book().revision, initialBook.revision + 3)
  await stop()
  console.log('PASS second-page purchase, tax and payout once, cross-size ID reuse, reopen and connection reset')

  // The setup shutdown predates all listings and cannot prove the final market was backed up.
  const fresh = fs.readdirSync(backups).filter(name => name.endsWith('-shutdown.zip') && !priorBackups.has(name))
  assert.equal(fresh.length, 1, server.log)
  const drillRoot = path.join(cwd, 'restored')
  const drill = spawnSync('java', ['-Djava.awt.headless=true', '-cp', path.join(root, 'platform/minestom/build/install/craftov/lib/*'),
    'net.infnetwork.snowball.craftov.storage.RestoreDrill', path.join(backups, fresh[0]), drillRoot], {
    cwd, encoding: 'utf8', timeout: 30000,
    env: { PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8' }
  })
  assert.equal(drill.status, 0, drill.error?.message || drill.stderr)
  for (const file of [seller.file, buyer.file, filler.file, path.join(cwd, 'minestom-data/market.json')]) {
    const relative = path.relative(cwd, file)
    assert.deepEqual(fs.readFileSync(path.join(drillRoot, relative)), fs.readFileSync(file), relative)
  }
  console.log('PASS final shutdown backup restores all three profiles and the market byte for byte')
}

async function receiptWindows () {
  await start()
  const s = await login('S'), t = await login('T'), b = await login('B')
  await stop()
  seed(s, [])
  seed(t, [], 2)
  seed(b, [])
  const directory = path.join(cwd, 'minestom-data')
  const file = path.join(directory, 'market.json')
  const now = Date.now()
  const offers = {}
  function add (owner, price, expires, serial) {
    const id = randomBytes(16).toString('hex')
    const item = { id: 'screws', amount: 2, extra: { serial } }
    offers[id] = { id, seller: owner._client.uuid, sellerName: owner.username, item, price, created: now - 120000, expires }
    return id
  }
  const restricted = add(t, 500, now + 3600000, 1)
  const expired = [add(s, 550, now + 4500, 2), add(s, 551, now + 4500, 3)]
  fs.writeFileSync(file, JSON.stringify({ revision: 1, listings: offers }))
  await start()
  const seller = await login('S'), buyer = await login('B')
  await panel(buyer, 'search screws', '交易行')
  const page = await pick(buyer, 0, '螺丝钉盒')
  tooltip(page, 0, '卖家等级不足 3 · 仅系统可买')
  await ask(buyer, 'buy ' + restricted, '双方账号等级')
  const receipts = () => seller.lines.filter(x => x.includes('已过期'))
  await wait(() => receipts().length >= 2, 'both expired listings returned', 26000)
  assert.deepEqual(receipts(), Array(2).fill('交易行「螺丝钉盒」×2已过期，已退回暂存箱。'))
  assert(!seller.lines.some(x => /税后入账|系统收购款/.test(x)))
  assert.equal(profile(seller).money, 10000)
  assert.deepEqual(profile(seller).mailbox, expired.map(id => offers[id].item))
  assert.deepEqual(Object.keys(book().listings), [restricted])
  await stop()
  await start()
  const rejoined = await login('S')
  assert.deepEqual(profile(rejoined).mailbox, expired.map(id => offers[id].item))
  assert(!rejoined.lines.some(x => /交易行「|税后入账|系统收购款/.test(x)))
  await stop()
  console.log('PASS offline seller level and two expiry notices without a sale, no replay after restart')
}

async function exercise () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  fs.accessSync(launcher, fs.constants.X_OK)
  fs.accessSync(path.join(root, 'build/world-content/maps/proving.yml'))
  cwd = fs.mkdtempSync(path.join(root, 'build/market-'))
  console.log('Isolated Minestom', port, cwd, tag)
  if (process.argv.includes('--notices')) return receiptWindows()
  if (shortStash) return shortStashWindows()
  if (direct) return stashWindows()
  if (compact) return compactWindows()
  if (condition) return helmetWindows()
  if (search) await searchWindows()
  await start()
  const first = await login('S'), second = await login('B'), third = await login('C')
  await stop()
  const stack = { id: 'screws', amount: 2, future: { serial: 123 } }
  seed(first, [stack, stack, stack, stack])
  seed(second, [])
  seed(third, [])
  await start()
  let seller = await login('S'), buyer = await login('B'), rival = await login('C')
  const low = await login('L')
  seller.chat('/cv')
  const dialog = await wait(() => seller.dialogs.find(d => d.actions?.some(b => b.label === '交易行')), 'terminal')
  const action = dialog.actions.find(b => b.label === '交易行')?.action.command
  assert(action)
  await page(seller, () => seller.chat(action), '交易行')
  await pick(seller, 40, '从仓库上架')
  let price = await pick(seller, 0, '整组定价')
  if (search) {
    price = await pick(seller, 16, '整组定价')
    const before = price.slots[13].componentMap.get('lore')
    const input = await prompt(seller)
    price = await page(seller, () => respond(seller, input), '整组定价')
    assert.deepEqual(price.slots[13].componentMap.get('lore'), before)
    price = await pick(seller, 22, '整组定价')
    console.log('PASS cancellation preserves the adjusted price and listing controls')
  }
  const mine = await page(seller, () => { click(seller, price, 26); click(seller, price, 26) }, '我的上架')
  assert.equal(Object.keys(book().listings).length, 1)
  assert.equal(listing().price, 510)
  assert.equal(profile(seller).money, 9990)
  assert.equal(profile(seller).stash.length, 3)
  const id = listing().id
  await panel(low, 'search screws', '交易行')
  tooltip(await pick(low, 0, '螺丝钉盒'), 0, '需要账号等级 3 才能购买')
  await ask(low, `buy ${id}`, '账号等级')
  await ask(buyer, `cancel ${id}`, '只能撤销自己的挂单')
  await page(seller, () => { click(seller, mine, 0); click(seller, mine, 0) }, '我的上架')
  assert.deepEqual(profile(seller).mailbox, [stack])
  assert.equal(profile(seller).money, 9990)
  assert.equal(listing(), undefined)
  await ask(seller, 'list 1 1531', '整组售价')
  await ask(seller, 'list 1 501', '已上架')
  const order = listing().id
  await ask(seller, `buy ${order}`, '不能购买自己的商品')
  console.log('PASS terminal, duplicate listing and cancellation, fees, price ceiling and level checks')

  const pages = await Promise.all([buyer, rival].map(async b => {
    const result = await panel(b, 'search screws', '交易行')
    assert.equal(model(result.slots[0]), 'craftov:screws')
    return pick(b, 0, '螺丝钉盒')
  }))
  click(buyer, pages[0], 0)
  click(buyer, pages[0], 0)
  click(rival, pages[1], 0)
  await message(seller, '税后入账', 0)
  await sleep(300)
  const bought = [profile(buyer), profile(rival)]
  assert.equal(bought.filter(p => p.money === 9499).length, 1)
  assert.equal(bought.filter(p => p.money === 10000).length, 1)
  assert.deepEqual(bought.flatMap(p => p.stash), [stack])
  assert.equal(profile(seller).money, 10456)
  assert.equal(profile(seller).stats.market_sales, 1)
  assert.equal(profile(seller).stats.market_income, 476)
  const winner = bought[0].money === 9499 ? buyer : rival
  assert.deepEqual(seller.lines.filter(line => line.includes('税后入账')), [
    `交易行「螺丝钉盒」×2 已由玩家「${winner.username}」买下，成交价 ◈501，税费 ◈25，税后入账 ◈476`
  ])
  assert.equal(book().history.screws.length, 1)
  await ask(rival, `buy ${order}`, '商品不存在')
  console.log('PASS simultaneous purchase and stale clicks transfer one stack and one payout')

  await ask(seller, 'list 1 500', '已上架')
  const offline = listing().id
  seller.quit()
  await wait(() => !bots.has(seller), 'seller logout')
  await sleep(300)
  await ask(buyer, `buy ${offline}`, '已存入仓库')
  seller = await login('S')
  assert.equal(profile(seller).money, 10921)
  assert.equal(profile(seller).stats.market_sales, 2)
  assert.deepEqual(profile(seller).extra, { retained: true })
  console.log('PASS offline seller receives the taxed payout and retains unknown fields')

  await ask(seller, 'list 1 500', '已上架')
  const crashOrder = listing().id
  const before = profile(buyer)
  const base = profile(seller)
  const dir = path.join(cwd, 'minestom-data')
  // Directory notifications on macOS may arrive after all renames. Watch the actual commit
  // marker during this one command, yielding to the client between short polling bursts.
  const marker = path.join(dir, 'market.pending')
  assert(!fs.existsSync(marker))
  buyer.chat('/cv market buy ' + crashOrder)
  const until = Date.now() + 5000
  while (!fs.existsSync(marker)) {
    assert(!server.closed && Date.now() < until, 'missed journal publication')
    await new Promise(resolve => setImmediate(resolve))
  }
  server.stopping = true
  assert(server.child.kill('SIGKILL'))
  await wait(() => server.closed && !bots.size, 'kill at journal publication')
  assert.equal(server.child.signalCode, 'SIGKILL')
  assert(fs.existsSync(marker), 'the crash test requires a genuinely pending transaction')
  for (let attempt = 0; attempt < 2; attempt++) {
    await start()
    seller = await login('S')
    buyer = await login('B')
    assert(!fs.existsSync(path.join(dir, 'market.pending')))
    assert.equal(listing(), undefined)
    assert.equal(profile(seller).money, base.money + 475)
    assert.equal(profile(seller).stats.market_sales, 3)
    assert.equal(profile(seller).stats.market_income, 1426)
    assert.deepEqual(profile(seller).mailbox, [stack])
    assert.equal(profile(buyer).money, before.money - 500)
    assert.deepEqual(profile(buyer).stash, [...before.stash, stack])
    await ask(buyer, `buy ${crashOrder}`, '商品不存在')
    await stop()
  }
  console.log('PASS SIGKILL with a pending transaction and two clean restarts without replay')

  // The cancelled item has a single path back into storage, even across the crash.
  await start()
  seller = await login('S')
  buyer = await login('B')
  const returned = await page(seller, () => seller.chat('/cv mailbox'), '暂存箱')
  const claimed = await page(seller, () => { click(seller, returned, 9); click(seller, returned, 9) }, '暂存箱')
  seller.closeWindow(claimed)
  await wait(() => !profile(seller).mailbox.length, 'durable return')
  assert.deepEqual(profile(seller).stash, [stack])
  await ask(seller, 'list 1 500', '已上架')
  const last = listing().id
  const startMoney = profile(seller).money
  const mark = seller.lines.length
  seller.chat('/cv queue proving NORMAL')
  await message(seller, '· proving · 小队', mark)
  await ask(seller, 'mine', '交易行只在大厅')
  await ask(buyer, 'buy ' + last, '已存入仓库')
  assert(profile(seller).activeRaid)
  assert.equal(profile(seller).money, startMoney + 475)
  await stop()
  await start()
  seller = await login('S')
  let after = profile(seller)
  assert(!after.activeRaid && !after.deployment)
  assert.equal(after.money, startMoney + 475)
  assert.equal(after.stats.market_sales, 4)
  assert.equal(after.mail.length, 1)
  assert.deepEqual(after.mailbox, [])
  assert.deepEqual(after.stash, [])
  assert.equal(listing(), undefined)
  await stop()
  console.log('PASS single mailbox return, live raid sale and shutdown compensation without duplicate gear')

  // A live sale must not replace the borrowed items in a practice instance.
  seed(seller, [stack])
  await start()
  seller = await login('S')
  buyer = await login('B')
  await ask(seller, 'list 1 500', '已上架')
  const practiceOrder = listing().id
  const original = profile(seller)
  const rangeMark = seller.lines.length
  seller.chat('/cv range')
  await message(seller, '已进入个人靶场', rangeMark)
  const terminal = () => seller.inventory.slots[44]
  await wait(() => terminal()?.name === 'compass', 'borrowed practice compass')
  await ask(buyer, 'buy ' + practiceOrder, '已存入仓库')
  await wait(() => profile(seller).money === original.money + 475, 'practice seller payment')
  await sleep(500)
  assert.equal(terminal().name, 'compass', 'market callback replaced the practice inventory')
  assert.deepEqual(profile(seller).loadout, original.loadout)
  const leaveMark = seller.lines.length
  seller.chat('/cv leave')
  await message(seller, '原配装已恢复', leaveMark)
  await wait(() => terminal()?.name !== 'compass', 'real inventory after practice')
  after = profile(seller)
  assert.equal(after.money, original.money + 475)
  assert.equal(after.stats.market_sales, original.stats.market_sales + 1)
  assert.deepEqual(after.loadout, original.loadout)
  assert.equal(after.activeRaid ?? null, null)
  await stop()
  console.log('PASS a live sale during private practice keeps the temporary inventory and the correct payout')

  // An unreadable market without a pending commit is isolated from ordinary logins.
  const file = path.join(dir, 'market.json')
  fs.writeFileSync(file, '{broken')
  await start()
  seller = await login('S')
  await ask(seller, 'mine', '交易行暂停开放')
  assert.equal(profile(seller).money, after.money)
  await stop()
  assert.equal(fs.readFileSync(file, 'utf8'), '{broken')
  console.log('PASS corrupt market remains untouched, regular accounts still load')
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
exercise().catch(error => {
  process.exitCode = 1
  console.error(error, server?.log)
  for (const b of bots) console.error(b.username, b.lines.slice(-8))
}).finally(async () => {
  for (const bot of bots) bot.quit()
  if (server && !server.closed) {
    server.child.stdin.write('stop\n')
    for (let i = 0; i < 200 && !server.closed; i++) await sleep(100)
    if (!server.closed) server.child.kill('SIGKILL')
  }
  if (cwd && (!server || server.closed)) fs.rmSync(cwd, { recursive: true, force: true })
})
