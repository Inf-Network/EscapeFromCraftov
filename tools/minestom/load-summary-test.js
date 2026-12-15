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
const port = Number(process.env.PORT ?? 26423)
assert([26423, 27074, 27075].includes(port))
const packed = process.argv.includes('--pack')
const automatic = process.argv.includes('--auto')
assert(process.argv.slice(2).every(flag => ['--pack', '--auto'].includes(flag)))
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
  return current && current !== previous && current.slots[current.inventoryStart - 5]?.customLore?.length &&
    Number.isInteger(current.revision) && current
}

function checkSummary (window, raid, moved = false) {
  // The flat rig and its worn backpack are distinct insured records. A compact preview
  // repeats the worn bag above the equipment-free player inventory, never its contents.
  const marked = window.slots.flatMap((item, slot) => {
    const lore = item?.customLore?.map(text) ?? []
    const hits = lore.filter(line => line === '✔ 本局已投保')
    assert(hits.length <= 1, `Repeated insurance label in slot ${slot}`)
    return hits.length ? [slot] : []
  })
  const expected = raid ? (window.inventoryStart === 27 ? [7, 36] : [18, 36, 63]) : []
  assert.deepEqual(marked, expected, 'personal insurance indicators on mirrored and carried items')
  const button = window.slots[window.inventoryStart - 5]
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

function tap (window, slot, mouseButton = 0, mode = 0) {
  assert(Number.isInteger(window.revision))
  bot._client.write('window_click', { windowId: window.id, stateId: window.revision, slot, mouseButton, mode,
    changedSlots: [], cursorItem: null })
}

async function automaticBag (first) {
  const hint = height => bot._client.write('custom_payload', { channel: 'craftov:layout_hint', data: Buffer.from([height]) })
  assert.equal(first.inventoryStart, 54)
  const offers = []
  bot._client.on('custom_payload', ({ channel, data }) => {
    if (channel === 'craftov:layout_offer') offers.push([...data])
  })
  bot._client.write('custom_payload', { channel: 'craftov:hello', data: Buffer.from([1]) })
  await wait(() => offers.length, 'layout offer')
  assert.deepEqual(offers, [[1]])
  hint(1)
  await sleep(150)
  assert(bot.currentWindow === first)
  tap(first, 49)
  const small = await wait(() => page(first), 'short bag')
  assert.equal(small.inventoryStart, 27)
  assert(small.revision > 0)
  checkSummary(small, true)
  assert(text(small.title).startsWith('行动背包 3/13'))
  assert(text(small.slots[7].customLore.at(-1)).includes('仅展示'))
  assert.equal(text(small.slots[10].customName), '快捷栏 · 2/7 格')
  assert.equal(text(small.slots[14].customName), '背包 · 1/6 格')
  assert.equal(text(small.slots[16].customName), '安全箱 · 1/3 格')
  for (const slot of [1, 3, 5, 7, 10, 12, 14, 16, 26, 27, 56, 62]) tap(small, slot)
  tap(small, 3, 1, 1)
  tap(small, 7, 40, 2)
  await sleep(230)
  assert(bot.currentWindow === small)
  assert.equal(small.slots[57].count, 2)
  assert(!small.selectedItem)
  // Reuse the six-row ID. Its slot 57 used to be a carry cell and is now hotbar slot 3.
  let current = small
  for (let i = 0; current.id !== first.id && i < 130; i++) {
    const old = current
    tap(old, 22)
    current = await wait(() => page(old), 'cycle bag ID')
  }
  assert.equal(current.id, first.id)
  assert.notEqual(current.revision, first.revision)
  tap(first, 57, 1)
  await sleep(180)
  assert(bot.currentWindow === current)
  const reused = current
  tap(reused, 22)
  current = await wait(() => page(reused), 'second compact generation')
  assert.equal(current.id, small.id)
  assert.notEqual(current.revision, small.revision)
  for (const old of [small, { id: current.id, revision: 0 }, { id: current.id, revision: current.revision + 1 }]) {
    const syncs = current.syncs
    tap(old, 57, 1)
    await wait(() => current.syncs > syncs, 'stale bag resync')
    await sleep(170)
    assert(bot.currentWindow === current)
    assert.equal(current.slots[57].count, 2)
  }
  tap(current, 57, 1)
  tap(current, 57, 1)
  const next = await wait(() => page(current), 'hotbar transfer')
  checkSummary(next, true, true)
  assert.equal(next.slots[57], null)
  tap(next, 24)
  const safe = await wait(() => bot.currentWindow && bot.currentWindow !== next &&
    bot.currentWindow.slots[1]?.count === 2 && Number.isInteger(bot.currentWindow.revision) && bot.currentWindow, 'secure contents')
  assert.equal(safe.inventoryStart, 27)
  tap(safe, 22)
  const back = await wait(() => page(safe), 'return to compact bag')
  assert.equal(back.inventoryStart, 27)
  checkSummary(back, true, true)
  hint(0)
  await sleep(150)
  assert(bot.currentWindow === back)
  tap(back, 22)
  const tall = await wait(() => page(back), 'return to six rows')
  assert.equal(tall.inventoryStart, 54)
  console.log(`PASS negotiated rows, inert previews, secure return, reused IDs ${first.id}/${small.id}, compact states ${small.revision}/${current.revision}`)
  return tall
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
  bot._client.on('window_items', packet => {
    const current = bot.currentWindow
    if (!current || current.id !== packet.windowId) return
    current.revision = packet.stateId
    current.syncs = (current.syncs || 0) + 1
  })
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
  let updated
  if (automatic) updated = await automaticBag(bag)
  else {
    await bot.clickWindow(3, 0, 0)
    updated = await wait(() => page(bag), 'secure transfer')
  }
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
