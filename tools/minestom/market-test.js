// Run after :platform:minestom:installDist in the market worktree. Only this child owns the fixture.
const assert = require('node:assert/strict')
const { spawn } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const simplify = fromBot('prismarine-nbt').simplify
const port = 26221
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

async function start () {
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
    JAVA_OPTS: '-Djava.awt.headless=true', CRAFTOV_CONTENT: path.join(root, 'build/world-content'),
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
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, username: tag + suffix, version: '1.21.11',
    auth: 'offline', viewDistance: 'tiny', logErrors: false })
  bots.add(bot)
  bot.lines = []
  bot.pages = new WeakSet()
  bot.dialogs = []
  bot.on('windowOpen', page => bot.pages.add(page))
  bot._client.on('show_dialog', packet => bot.dialogs.push(simplify(packet.dialog.data)))
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.once('end', () => bots.delete(bot))
  bot.on('error', error => { bot.failure = error })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  await message(bot, '独立测试档案', 0)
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
  bot._client.write('window_click', { windowId: window.id, stateId: 0, slot, mouseButton: 0, mode: 0,
    changedSlots: [], cursorItem: null })
}
async function panel (bot, command, title) { return page(bot, () => bot.chat('/cv market ' + command), title) }
async function pick (bot, slot, title) { return page(bot, () => click(bot, bot.currentWindow, slot), title) }

function seed (bot, stash) {
  assert(server.closed)
  const fixture = { ...profile(bot), level: 5, money: 10000, stash, extra: { retained: true } }
  fs.writeFileSync(bot.file, JSON.stringify(fixture))
}

async function exercise () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  fs.accessSync(launcher, fs.constants.X_OK)
  fs.accessSync(path.join(root, 'build/world-content/maps/proving.yml'))
  cwd = fs.mkdtempSync(path.join(root, 'build/market-'))
  console.log('Isolated Minestom', port, cwd, tag)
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
  const price = await pick(seller, 0, '整组定价')
  const mine = await page(seller, () => { click(seller, price, 26); click(seller, price, 26) }, '我的上架')
  assert.equal(Object.keys(book().listings).length, 1)
  assert.equal(listing().price, 510)
  assert.equal(profile(seller).money, 9990)
  assert.equal(profile(seller).stash.length, 3)
  const id = listing().id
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
