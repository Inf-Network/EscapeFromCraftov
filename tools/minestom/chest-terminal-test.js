// Isolated 1.21.11 chest terminal test. Simulate pack acknowledgements without another listener.
const assert = require('node:assert/strict')
const { spawn } = require('node:child_process')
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
const port = 26392
const { simplify } = fromBot('prismarine-nbt')
const pack = path.join(root, 'build/minestom/pack/craftov.zip')
const hash = createHash('sha1').update(fs.readFileSync(pack)).digest('hex')
const prefix = 'p' + randomBytes(6).toString('hex')
const clients = new Set()
let sequence = 0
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

async function start (content = path.join(root, 'build/world-content')) {
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    CRAFTOV_PACK_URL: `http://127.0.0.1:${port}/fixture.zip`, CRAFTOV_PACK_SHA1: hash, CRAFTOV_PACK_COMPACT_V1_SHA1: hash,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '4', CRAFTOV_RECONNECT_SECONDS: '5',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: content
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
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  bot.lines = []
  bot.responses = new Map()
  bot.dialogs = []
  bot.windows = []
  bot.layoutOffers = []
  bot._client.on('custom_payload', ({ channel, data }) => {
    if (channel === 'craftov:layout_offer') bot.layoutOffers.push([...data])
  })
  bot._client.on('show_dialog', packet => bot.dialogs.push(simplify(packet.dialog.data)))
  bot.on('windowOpen', window => bot.windows.push(window))
  // Keep it on the window object, not keyed by the reusable container ID.
  bot._client.on('window_items', packet => {
    const window = bot.currentWindow
    if (window && window.id === packet.windowId) {
      window.revision = packet.stateId
      window.syncs = (window.syncs || 0) + 1
    }
  })
  bot._client.on('add_resource_pack', packet => {
    bot._client.write('resource_pack_receive', { uuid: packet.uuid, result: ['a', 'k'].includes(suffix) ? 0 : 1 })
  })
  bot._client.on('tab_complete', result => {
    if (bot.responses.has(result.transactionId)) bot.failure = Error('duplicate answer ' + result.transactionId)
    bot.responses.set(result.transactionId, result)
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
    bot.chat(cmd)
    return bot.expect(text, from)
  }
  bot.profile = () => JSON.parse(fs.readFileSync(file(suffix), 'utf8'))
  await bot.expect('独立测试档案')
  await wait(() => server.log.includes(`player=${username} status=`), 'pack status')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

async function complete (bot, text) {
  const transactionId = ++sequence
  bot._client.write('tab_complete', { transactionId, text })
  const reply = await wait(() => {
    if (bot.failure) throw bot.failure
    return bot.responses.get(transactionId)
  }, 'completion ' + text, 3000)
  const start = text.lastIndexOf(' ') + 1
  assert.equal(reply.start, start, text)
  assert.equal(reply.length, text.length - start, text)
  const names = reply.matches.map(m => m.match)
  assert.equal(names.length, new Set(names).size, text)
  return names
}

async function expect (bot, text, names) {
  assert.deepEqual((await complete(bot, text)).sort(), [...names].sort(), text)
}

const title = window => JSON.stringify(window.title)
const label = (window, slot) => JSON.stringify(window.slots[slot]?.components || [])
const model = (window, slot) => window.slots[slot]?.componentMap.get('item_model')?.data
const find = (window, text) => {
  const slot = window.slots.slice(0, window.inventoryStart).findIndex((item, i) => label(window, i).includes(text))
  assert(slot >= 0, `missing ${text} on ${title(window)}`)
  return slot
}
function click (bot, window, slot, mode = 0, mouseButton = 0) {
  assert(Number.isInteger(window.revision), 'window content missing')
  bot._client.write('window_click', { windowId: window.id, stateId: window.revision, slot, mouseButton, mode, changedSlots: [], cursorItem: null })
}
async function chest (bot, action, text) {
  const index = bot.windows.length
  if (typeof action === 'string') bot.chat(action)
  else action()
  const window = await wait(() => {
    if (bot.failure) throw bot.failure
    return bot.windows[index]
  }, `open ${text}`)
  assert(title(window).includes(text), title(window))
  return window
}
const pick = (bot, slot, text) => chest(bot, () => click(bot, bot.currentWindow, slot), text)
async function dialog (bot, action, text) {
  const index = bot.dialogs.length
  if (typeof action === 'string') bot.chat(action)
  else action()
  const page = await wait(() => bot.dialogs[index], `dialog ${text}`)
  assert(page.title.text.includes(text), page.title.text)
  return page
}
async function unchanged (bot, window, action) {
  const index = bot.windows.length
  action()
  await complete(bot, '/cv menu ')
  assert.equal(bot.windows.length, index)
  assert(bot.currentWindow === window, 'stale or inactive button replaced the current window')
}
async function wrap (bot, initial) {
  const [trio, ranked, start] = initial.inventoryStart === 27 ? [13, 14, 22] : [30, 32, 40]
  let current = initial
  for (let i = 0; i < 127; i++) current = await pick(bot, trio, '部署行动')
  assert.equal(current.id, initial.id, 'expected the same container ID after a complete cycle')
  console.log(`Reused window ${initial.id}, state ${initial.revision} -> ${current.revision}`)
  const version = current.revision
  const syncs = current.syncs
  await unchanged(bot, current, () => click(bot, initial, ranked))
  assert(version > 0 && version <= 32767 && version !== initial.revision)
  await wait(() => current.syncs > syncs, 'resync after same-ID old click')
  await unchanged(bot, current, () => click(bot, { id: current.id, revision: 0 }, start))
  assert.equal(current.revision, version)
  // Exercise Mineflayer's own state tracking, including resync after a rejected click.
  await chest(bot, () => bot.clickWindow(ranked, 1, 0).catch(error => { bot.failure = error }), '排位')
  console.log('PASS recycled ID rejects old/zero revisions, current right click still works')
  return pick(bot, ranked, '部署行动')
}

function cargo (profile) {
  const { loadout, secure, stash, mailbox, money } = profile
  return { loadout, secure, stash, mailbox, money }
}

async function lowerInventory (bot) {
  const before = cargo(bot.profile())
  assert.equal(before.loadout[3].id, 'screws')
  assert.equal(before.loadout[3].amount, 3)
  assert.equal(before.stash[0].id, 'gold_bar')
  assert.equal(before.secure[0].id, 'pocket_watch')
  const main = await chest(bot, '/cv menu chest', '战术终端')
  for (const [rows, action] of [[6, null], [5, 10], [3, 26], [3, 18]]) {
    const page = action === null ? main : await pick(bot, action, action === 18 ? '战术终端' : '部署行动')
    assert.equal(page.inventoryStart, rows * 9)
    const slot = page.inventoryStart + 27 + 3
    const version = page.revision
    assert(version > 0)
    assert.equal(model(page, slot), 'minecraft:iron_nugget')
    for (const [mode, mouse] of [[0, 0], [0, 1], [1, 0], [1, 1], [2, 4], [4, 1]]) {
      const syncs = page.syncs
      await unchanged(bot, page, () => click(bot, page, slot, mode, mouse))
      await wait(() => page.syncs > syncs, 'resync lower half')
      assert.equal(page.revision, version)
      assert.equal(model(page, slot), 'minecraft:iron_nugget')
      assert.equal(page.slots[slot].count, 3)
      assert.equal(model(page, slot + 1), 'minecraft:string')
      assert.equal(page.slots[slot + 1].count, 2)
      assert(label(page, slot).includes('螺丝钉盒'))
      assert(label(page, slot + 1).includes('绝缘胶带'))
      assert(!page.selectedItem)
    }
  }
  await pick(bot, 25, '战术终端')
  const stash = await pick(bot, 11, '仓库')
  assert.equal(stash.revision, 0, 'ordinary storage must keep its unversioned protocol')
  const secure = await pick(bot, 51, '安全箱')
  assert.equal(secure.revision, 0)
  const again = await pick(bot, 49, '仓库')
  assert.equal(again.revision, 0)
  bot.closeWindow(again)
  await bot.ask('/cv status', '大厅')
  assert.deepEqual(cargo(bot.profile()), before)
  return before
}

async function shortcuts (a, b) {
  const labels = ['邮件', '个人战报', '暂存箱', '三行模式']
  const plain = await dialog(b, '/cv', '战术终端')
  assert.equal(plain.columns, 4)
  assert(plain.actions.every(button => button.width === 66))
  assert.deepEqual(plain.actions.slice(8, 12).map(button => button.label), labels)
  const art = await dialog(a, '/cv', '战术终端')
  assert.equal(art.columns, 4)
  assert.deepEqual(art.actions.map(button => button.label), labels)
  const tokens = art.actions.map(button => button.action.command)
  for (const token of tokens) assert(JSON.stringify(art.body).includes(token))
  b.chat(tokens[1])
  b.chat(tokens[3])
  await complete(b, '/cv menu ')
  assert.equal(b.dialogs.at(-1), plain)
  assert(!b.currentWindow)
  const reports = await dialog(a, tokens[1], '个人战报')
  a.chat(tokens[1])
  a.chat(tokens[0])
  await complete(a, '/cv menu ')
  assert.equal(a.dialogs.at(-1), reports)
  assert(!a.currentWindow)
  const returned = await dialog(a, reports.exit_action.action.command, '战术终端')
  assert(returned.actions.every(button => !tokens.includes(button.action.command)))
  a.chat(tokens[2])
  a.chat(tokens[3])
  await complete(a, '/cv menu ')
  assert(!a.currentWindow)
  const mail = await chest(a, returned.actions[0].action.command, '系统邮件')
  a.closeWindow(mail)
  const box = await chest(b, plain.actions[10].action.command, '暂存箱')
  b.closeWindow(box)
  console.log('PASS shared shortcut tokens, cross-player and stale clicks, report return, mail and overflow')
}

async function automaticRows () {
  const player = await login('v')
  const original = cargo(player.profile())
  const hint = (...values) => player._client.write('custom_payload', { channel: 'craftov:layout_hint', data: Buffer.from(values) })
  const hello = () => player._client.write('custom_payload', { channel: 'craftov:hello', data: Buffer.from([1]) })
  hint(1)
  await dialog(player, '/cv', '战术终端')
  assert.deepEqual(player.layoutOffers, [])
  hello()
  await wait(() => player.layoutOffers.length, 'one INF layout offer')
  hello()
  hint(1, 0); hint(2); hint(255); hint()
  await dialog(player, '/cv', '战术终端')
  assert.deepEqual(player.layoutOffers, [[1]])
  hint(1)
  const short = await chest(player, '/cv', '战术终端')
  assert.equal(short.inventoryStart, 27)
  const deployment = await pick(player, 0, '部署行动')
  assert.equal(deployment.inventoryStart, 27)
  await pick(player, 18, '战术终端')
  for (const [slot, name] of [[2, '安全箱'], [9, '商人'], [10, '交易行'], [14, '系统邮件'], [16, '暂存箱']]) {
    const child = await pick(player, slot, name)
    assert.equal(child.inventoryStart, 27, name)
    assert(child.revision > 0, name)
    await chest(player, '/cv', '战术终端')
  }
  const old = await pick(player, 1, '仓库')
  assert.equal(old.inventoryStart, 27)
  await unchanged(player, old, () => { hint(0); hint(0) })
  const resized = await pick(player, 17, '仓库')
  assert.equal(resized.inventoryStart, 54, 'resize affects only the next window')
  await unchanged(player, resized, () => click(player, old, 8))
  assert.equal((await chest(player, '/cv market', '交易行')).inventoryStart, 54)
  player.closeWindow(player.currentWindow)
  await dialog(player, '/cv', '战术终端')
  hint(1)
  assert.equal((await chest(player, '/cv market', '交易行')).inventoryStart, 27)
  assert.equal((await pick(player, 16, '交易行')).inventoryStart, 54)
  hint(0); hint(1)
  assert.equal((await chest(player, '/cv market', '交易行')).inventoryStart, 54)
  assert.equal((await chest(player, '/cv stash', '仓库')).inventoryStart, 27)
  player.closeWindow(player.currentWindow)
  await dialog(player, '/cv menu dialog', '战术终端')
  hint(0); hint(1)
  await dialog(player, '/cv', '战术终端')
  assert.equal((await chest(player, '/cv menu chest', '战术终端')).inventoryStart, 54)
  hint(1)
  assert.equal((await chest(player, '/cv stash', '仓库')).inventoryStart, 54)
  player.closeWindow(player.currentWindow)
  await dialog(player, '/cv menu dialog', '战术终端')
  assert.deepEqual(cargo(player.profile()), original)
  player.quit()
  await wait(() => !clients.has(player), 'automatic layout logout')
  await sleep(450)
  const fresh = await login('v')
  await dialog(fresh, '/cv', '战术终端')
  assert.equal((await chest(fresh, '/cv stash', '仓库')).inventoryStart, 54)
  fresh.closeWindow(fresh.currentWindow)
  fresh._client.write('custom_payload', { channel: 'craftov:hello', data: Buffer.from([1]) })
  await wait(() => fresh.layoutOffers.length, 'repeat negotiation after reconnect')
  fresh._client.write('custom_payload', { channel: 'craftov:layout_hint', data: Buffer.from([1]) })
  await dialog(fresh, '/cv', '战术终端')
  assert.equal((await chest(fresh, '/cv menu auto', '战术终端')).inventoryStart, 27)
  await chest(fresh, '/cv menu chest', '战术终端')
  assert.equal((await chest(fresh, '/cv deploy auto', '部署行动')).inventoryStart, 27)
  assert.equal((await chest(fresh, '/cv stash', '仓库')).inventoryStart, 27)
  assert.equal((await chest(fresh, '/cv market', '交易行')).inventoryStart, 27)
  assert.deepEqual(cargo(fresh.profile()), original)
  fresh.quit()
  console.log('PASS INF auto rows, exact offer, malformed hints, resize, hand overrides and vanilla reconnect')
}

async function childLayouts (a, b) {
  const before = cargo(a.profile())
  const compact = await chest(a, '/cv menu compact', '战术终端')
  const stash = await pick(a, 1, '仓库')
  assert.equal(stash.inventoryStart, 27, 'short terminal opens short stash')
  assert(stash.revision > 0 && label(stash, 8).includes('六行'))
  await unchanged(a, stash, () => click(a, compact, 1))
  assert.equal((await chest(b, '/cv stash', '仓库')).inventoryStart, 54, 'separate player')
  assert.equal((await pick(a, 8, '仓库')).inventoryStart, 54)
  await chest(a, '/cv', '战术终端')
  const market = await pick(a, 10, '交易行')
  assert.equal(market.inventoryStart, 27, 'stash switch does not resize the market')
  assert.equal((await pick(a, 16, '交易行')).inventoryStart, 54)
  assert.equal((await chest(a, '/cv stash', '仓库')).inventoryStart, 54, 'implicit reopen preserves overrides')
  await chest(a, '/cv deploy compact', '部署行动')
  assert.equal((await chest(a, '/cv stash', '仓库')).inventoryStart, 27)
  assert.equal((await chest(a, '/cv market', '交易行')).inventoryStart, 27)
  assert.equal((await pick(a, 16, '交易行')).inventoryStart, 54)
  await chest(a, '/cv', '战术终端')
  assert.equal((await pick(a, 10, '交易行')).inventoryStart, 54, 'implicit terminal reopen preserves market size')
  assert.equal((await chest(a, '/cv stash', '仓库')).inventoryStart, 27, 'market switch does not resize the stash')
  await chest(a, '/cv menu chest', '战术终端')
  assert.equal((await pick(a, 11, '仓库')).inventoryStart, 54)
  assert.equal((await chest(a, '/cv market', '交易行')).inventoryStart, 54)
  a.closeWindow(a.currentWindow)
  b.closeWindow(b.currentWindow)
  await dialog(a, '/cv menu dialog', '战术终端')
  await a.ask('/cv status', '大厅')
  assert.deepEqual(cargo(a.profile()), before)
  console.log('PASS terminal row choice reaches both inventories, isolated switches, second player and cargo')
}

async function compact (a, b) {
  const first = await dialog(a, '/cv', '战术终端')
  const stale = first.actions.find(action => action.label === '个人战报').action.command
  const regular = await chest(a, '/cv menu chest', '战术终端')
  assert(label(regular, 35).includes('切换三行模式'))
  const short = await chest(a, () => { click(a, regular, 35); click(a, regular, 35) }, '战术终端')
  assert.equal(short.inventoryStart, 27)
  assert(!title(short).includes('craftov:ui'))
  assert.equal(model(short, 0), 'craftov:ui/icon_deploy')
  assert.equal(model(short, 25), 'craftov:ui/icon_mode')
  for (let slot = 0; slot < 27; slot++) assert(short.slots[slot], `empty compact slot ${slot}`)
  await unchanged(a, short, () => { a.chat(stale); click(a, regular, 9) })
  const deploy = await pick(a, 0, '部署行动')
  assert.equal(deploy.inventoryStart, 27)
  assert.equal(model(deploy, 22), 'craftov:ui/icon_start')
  for (const text of ['预计保费', '普通 8%', '金色 12%', '红色 16%', '找回率 70%', '30 分钟', '作废退费不理赔']) {
    assert(label(deploy, 17).includes(text), `missing ${text}: ${label(deploy, 17)}`)
  }
  assert(label(deploy, 20).includes('战备') && label(deploy, 20).includes('入场'))
  const hot = await pick(a, find(deploy, '赤渊地热站'), '机密')
  await unchanged(a, hot, () => click(a, hot, 9))
  const high = await pick(a, 11, '绝密')
  assert(label(high, 20).includes('250,000'))
  const long = await pick(a, 25, '绝密')
  assert.equal(long.inventoryStart, 45)
  await unchanged(a, long, () => click(a, high, 22))
  const restored = await pick(a, 26, '绝密')
  assert.equal(restored.inventoryStart, 27)
  await pick(a, find(restored, '试验场'), '试验场')
  const normal = await pick(a, 9, '常规')
  const toggled = await chest(a, () => { click(a, normal, 17); click(a, normal, 17) }, '常规')
  assert(label(toggled, 17).includes('关闭自动投保'))
  await a.expect('自动投保已开启')
  assert.equal(a.lines.filter(line => line.includes('自动投保已开启')).length, 1)
  const fallback = await chest(b, '/cv deploy COMPACT', '部署行动')
  assert.equal(fallback.inventoryStart, 27)
  assert.equal(model(fallback, 22), undefined)
  await wrap(b, fallback)
  await pick(b, 18, '战术终端')
  await dialog(b, '/cv menu dialog', '战术终端')
  await dialog(b, '/cv deploy', '部署行动')
  const back = await chest(b, '/cv menu compact', '战术终端')
  assert.equal(back.inventoryStart, 27)
  assert.equal(model(back, 0), undefined)
  const full = await pick(b, 25, '战术终端')
  assert.equal(full.inventoryStart, 54)
  await dialog(b, () => click(b, full, 35, 0, 1), '战术终端')
  await dialog(b, '/cv', '战术终端')
  console.log('PASS packed and plain compact switches, all slots, single insurance toggle, tier and quote')

  const old = await chest(a, '/cv deploy', '试验场')
  await a.ask('/party invite ' + b.username, '已发出邀请')
  await b.ask('/party accept', '已加入小队')
  const changed = await chest(a, () => { click(a, old, 22); click(a, old, 22) }, '试验场')
  assert(label(changed, 19).includes('小队已变化') && label(changed, 19).includes(b.username))
  await unchanged(a, changed, () => click(a, old, 22))
  assert(!a.lines.some(line => line.includes('已加入匹配')))
  const member = await chest(b, '/cv deploy compact', '部署行动')
  click(b, member, 22)
  await b.expect('只有队长可以排队')
  click(a, changed, 22); click(a, changed, 22)
  await a.expect('已加入匹配 proving · NORMAL')
  await b.expect('已加入匹配 proving · NORMAL')
  const queued = await chest(a, '/cv', '匹配中')
  assert.equal(queued.inventoryStart, 27)
  assert(label(queued, 22).includes('取消匹配'))
  assert.equal(model(queued, 22), 'craftov:ui/icon_cancel')
  assert.equal(model(queued, 18), 'craftov:ui/arrow_left')
  assert(label(queued, 18).includes('继续匹配'))
  await unchanged(a, queued, () => { click(a, queued, 17); click(a, queued, 11); click(a, changed, 22) })
  const mate = await chest(b, '/cv deploy', '匹配中')
  assert(label(mate, 22).includes('取消匹配') && label(mate, 22).includes('三人'))
  assert.equal(mate.slots[18].name, 'arrow')
  click(b, mate, 18)
  await wait(() => !b.currentWindow, 'leave compact menu without cancelling')
  await chest(b, '/cv', '匹配中')
  click(a, queued, 22); click(a, queued, 22)
  await Promise.all([a.expect('已取消匹配'), b.expect('已取消匹配')])
  await wait(() => !a.currentWindow && !b.currentWindow, 'close compact queue')
  assert.equal(a.lines.filter(line => line.includes('已加入匹配')).length, 1)
  assert.equal(a.lines.filter(line => line.includes('已取消匹配')).length, 1)
  assert.equal(a.lines.filter(line => line.includes('自动投保已开启')).length, 1)
  assert(!a.lines.some(line => line.includes('自动投保已关闭')))
  // Both dialog variants must persist the same choice as /cv menu compact.
  for (const bot of [a, b]) {
    const page = await dialog(bot, '/cv menu dialog', '战术终端')
    const token = page.actions.find(button => button.label === '三行模式').action.command
    assert.match(token, /^\/cv ui /)
    const menu = await chest(bot, token, '战术终端')
    assert.equal(menu.inventoryStart, 27)
    if (bot === b) {
      await dialog(b, () => click(b, menu, 25, 0, 1), '战术终端')
      b.chat(token)
      await dialog(b, '/cv', '战术终端')
      assert(!b.currentWindow, 'a consumed shortcut must not change the dialog preference')
    }
  }
  // Deliberately make this connection disagree with the terminal preference before quitting.
  assert.equal((await chest(a, '/cv stash', '仓库')).inventoryStart, 27)
  assert.equal((await pick(a, 8, '仓库')).inventoryStart, 54)
  assert.equal((await chest(a, '/cv market', '交易行')).inventoryStart, 27)
  assert.equal((await pick(a, 16, '交易行')).inventoryStart, 54)
  assert.equal((await chest(b, '/cv stash', '仓库')).inventoryStart, 27)
  assert.equal((await chest(b, '/cv market', '交易行')).inventoryStart, 27)
  a.quit(); b.quit()
  await wait(() => !clients.has(a) && !clients.has(b), 'compact logout')
  await sleep(450)
  const reset = await login('l')
  assert.equal((await chest(reset, '/cv market', '交易行')).inventoryStart, 54)
  assert.equal((await chest(reset, '/cv stash', '仓库')).inventoryStart, 54)
  reset.closeWindow(reset.currentWindow)
  await dialog(reset, '/cv', '战术终端')
  reset.quit()
  const again = await login('k')
  assert.equal((await chest(again, '/cv stash', '仓库')).inventoryStart, 27, 'restore before first terminal visit')
  assert.equal((await chest(again, '/cv market', '交易行')).inventoryStart, 27)
  console.log('PASS direct stash and market reconnect after opposing overrides and dialog reset')
  const home = await chest(again, '/cv', '战术终端')
  assert.equal(home.inventoryStart, 27)
  await unchanged(again, home, () => click(again, changed, 22))
  assert.equal((await pick(again, 1, '仓库')).inventoryStart, 27, 'reconnect inherits terminal layout')
  assert.equal((await chest(again, '/cv market', '交易行')).inventoryStart, 27)
  again.quit()
  console.log('PASS compact roster reconfirmation, leader-only signup, locked queue, single cancellation and reconnect')
}

async function exercise (a, b, c) {
  await shortcuts(a, b)
  const old = await dialog(a, '/cv', '战术终端')
  assert(JSON.stringify(old).includes('craftov:panel'))
  const plain = await dialog(b, '/cv deploy', '部署行动')
  const oldToken = plain.actions.find(x => x.label === '开始匹配').action.command
  await expect(a, '/cv menu ', ['auto', 'chest', 'compact', 'dialog'])
  await expect(a, '/cv deploy ', ['auto', 'chest', 'compact', 'dialog', 'chiyuan', 'proving', 'rustport'])
  await expect(a, '/cv queue ch', ['chiyuan'])
  await chest(a, '/cv menu chest', '战术终端')
  await dialog(a, '/cv deploy dialog', '部署行动')
  await dialog(a, '/cv', '战术终端')
  await chest(a, '/cv deploy chest', '部署行动')
  await dialog(a, '/cv menu DIALOG', '战术终端')
  await dialog(a, '/cv deploy', '部署行动')
  console.log('PASS switch either screen back to dialogs and re-enable chests')
  const main = await chest(a, '/cv menu chest', '战术终端')
  assert.equal(main.inventoryStart, 54)
  assert(title(main).includes('craftov:ui') && title(main).includes('craftov:label_22'))
  assert.equal(model(main, 9), 'craftov:ui/blank')
  assert.equal(model(main, 11), 'craftov:ui/icon_stash')
  assert.equal(model(main, 17), 'craftov:ui/icon_party')
  for (const [slot, text] of [[22, '邮件'], [31, '个人战报'], [36, '暂存箱']]) assert(label(main, slot).includes(text))
  for (const slot of [9, 10, 18, 19, 27, 28]) assert(label(main, slot).includes('开始行动'))
  await unchanged(a, main, () => {
    click(a, main, 11, 1)
    click(a, main, 9, 2)
    click(a, main, main.inventoryStart + 27, 1)
  })
  let first = await chest(a, () => { click(a, main, 9); click(a, main, 10) }, '部署行动')
  assert.equal(first.inventoryStart, 45)
  assert.equal(model(first, 20), 'craftov:ui/tier_normal')
  assert(label(first, 42).includes('入场') && label(first, 42).includes('战备'))
  await unchanged(a, first, () => click(a, main, 11))
  await pick(a, 36, '战术终端')
  await pick(a, 11, '仓库')
  a.closeWindow(a.currentWindow)
  await dialog(c, '/cv', '战术终端')
  const novice = await chest(c, '/cv deploy chest', '部署行动')
  assert.equal(find(novice, '训练行动'), 10)
  const tutorial = await pick(c, 26, '部署行动')
  assert.equal(tutorial.inventoryStart, 27)
  assert.equal(find(tutorial, '训练行动'), 1)
  const restoredTraining = await pick(c, 25, '部署行动')
  assert.equal(find(restoredTraining, '训练行动'), 10)
  click(c, restoredTraining, 10)
  await c.expect('已进入训练行动')
  await c.ask('/cv leave', '原配装已恢复')
  let fallback = await chest(b, '/cv deploy CHEST', '部署行动')
  fallback = await wrap(b, fallback)
  assert(!title(fallback).includes('craftov:ui'))
  assert.equal(model(fallback, 40), undefined)
  await unchanged(b, fallback, () => b.chat(oldToken))
  await pick(b, 36, '战术终端')
  click(b, b.currentWindow, 53)
  await wait(() => !b.currentWindow, 'close terminal')
  console.log('PASS default dialogs, opt-in, pack and plain slots, shortcuts, stale dialog, repeated and unsupported clicks')

  first = await chest(a, '/cv deploy', '部署行动')
  const hot = await pick(a, find(first, '赤渊'), '机密')
  await unchanged(a, hot, () => click(a, hot, 20))
  const secret = await pick(a, 24, '绝密')
  assert(label(secret, 42).includes('250,000'))
  const mark = a.lines.length
  click(a, secret, 40)
  await a.expect('入场至少需要', mark)
  await a.ask('/cv status', '大厅')
  const reopen = await chest(a, '/cv deploy chest', '绝密')
  await pick(a, find(reopen, '试验场'), '试验场')
  await pick(a, 20, '常规')
  const solo = await pick(a, 29, '试验场')
  await unchanged(a, solo, () => click(a, solo, 33))
  await pick(a, 30, '试验场')
  const fill = await pick(a, 33, '试验场')
  assert(!label(fill, 33).includes('✔'))
  const ranked = await pick(a, 32, '排位')
  const insured = await chest(a, () => { click(a, ranked, 34); click(a, ranked, 34) }, '试验场')
  assert(label(insured, 34).includes('关闭自动投保'))
  await unchanged(a, insured, () => click(a, ranked, 34))
  await a.expect('自动投保已开启')
  assert.equal(a.lines.filter(line => line.includes('自动投保已开启')).length, 1)
  console.log('PASS map tiers, entry rejection, solo, trio, fill, rank and insurance')

  await a.ask('/party invite ' + b.username, '已发出邀请')
  await b.ask('/party accept', '已加入小队')
  const changed = await chest(a, () => { click(a, insured, 40); click(a, insured, 41) }, '试验场')
  assert(label(changed, 38).includes('小队已变化') && label(changed, 38).includes(b.username))
  await unchanged(a, changed, () => click(a, insured, 40))
  assert(!a.lines.some(line => line.includes('已加入匹配')))
  const nonLeader = await chest(b, '/cv deploy chest', '部署行动')
  click(b, nonLeader, 40)
  await b.expect('只有队长可以排队')
  const joined = a.lines.length
  click(a, changed, 39); click(a, changed, 40)
  const line = await a.expect('已加入匹配 proving · NORMAL · 排位', joined)
  assert(!line.includes('自动补位'))
  await b.expect('已加入匹配 proving')
  await expect(a, '/cv deploy ', ['auto', 'chest', 'compact', 'dialog'])
  const queued = await chest(a, '/cv', '匹配中')
  assert(title(queued).includes('取消匹配'))
  const mate = await chest(b, '/cv deploy', '匹配中')
  assert(label(mate, 40).includes('取消匹配'))
  await unchanged(a, queued, () => { click(a, queued, 32); click(a, queued, 34); click(a, changed, 40) })
  assert.equal(a.lines.slice(joined).filter(s => s.includes('已加入匹配')).length, 1)
  click(a, queued, 40); click(a, queued, 41)
  await Promise.all([a.expect('已取消匹配', joined), b.expect('已取消匹配')])
  await wait(() => !a.currentWindow && !b.currentWindow, 'close both queue windows')
  await a.ask('/cv status', '大厅')
  assert.equal(a.lines.slice(joined).filter(s => s.includes('已取消匹配')).length, 1)
  console.log('PASS roster reconfirmation, leader check, duplicate queue and cancel, locked queued windows')

  const fresh = await chest(a, '/cv menu', '战术终端')
  await unchanged(a, fresh, () => { click(a, queued, 40); click(a, changed, 40) })
  const confirm = await pick(a, 28, '试验场')
  const start = a.lines.length
  click(a, confirm, 40)
  await a.expect('· proving · 小队', start)
  await b.expect('· proving · 小队')
  assert(a.profile().activeRaid && a.profile().activeRaid === b.profile().activeRaid)
  await expect(a, '/cv deploy ', [])
  await a.ask('/cv deploy chest', '请先回到大厅')
  await dialog(b, '/cv', '行动终端')
  for (const bot of [a, b]) await bot.ask('/cv leave confirm', '已放弃本次行动')
  await wait(() => !a.profile().activeRaid && !b.profile().activeRaid, 'return to lobby')
  await sleep(350)
  const after = await chest(a, '/cv', '战术终端')
  await unchanged(a, after, () => click(a, confirm, 40))
  a.quit()
  await wait(() => !clients.has(a), 'quit')
  await sleep(450)
  const again = await login('a')
  const home = await chest(again, '/cv', '战术终端')
  await unchanged(again, home, () => click(again, after, 9))
  assert.equal(again.profile().reports.length, 1)
  console.log('PASS deployment, raid isolation, return, per-player opt-in across reconnect, one report')
}

async function run () {
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/chest-terminal-'))
  fs.mkdirSync(path.dirname(file('a')), { recursive: true })
  const suffixes = ['a', 'b', 'c', 'k', 'l', 'v']
  for (const suffix of suffixes) {
    const name = prefix + suffix
    fs.writeFileSync(file(suffix), JSON.stringify({ name, uuid: nameToMcOfflineUUID(name), receivedStarter: true,
      briefed: true, tutorialDone: suffix !== 'c', level: 8, money: 150000, loadout: {}, stash: [] }), { flag: 'wx' })
  }
  const name = prefix + 'd'
  fs.writeFileSync(file('d'), JSON.stringify({ name, uuid: nameToMcOfflineUUID(name), receivedStarter: true,
    briefed: true, tutorialDone: true, level: 8, money: 150000,
    loadout: { 3: { id: 'screws', amount: 3 }, 4: { id: 'tape', amount: 2 } },
    secure: [{ id: 'pocket_watch', amount: 1 }], stash: [{ id: 'gold_bar', amount: 1 }] }), { flag: 'wx' })
  await start()
  const holder = await login('d')
  const before = await lowerInventory(holder)
  await automaticRows()
  const primary = await login('k')
  const second = await login('l')
  await childLayouts(primary, second)
  await compact(primary, second)
  await exercise(...await Promise.all(['a', 'b', 'c'].map(login)))
  await stop()
  assert.deepEqual(cargo(holder.profile()), before, 'shutdown must persist unchanged cargo')
  console.log('PASS occupied lower slots, shift, swap, drop, unchanged cargo after shutdown and zero-state stash')
  // Extra map definitions use the same template, never write to the exported maps.
  const original = path.join(root, 'build/world-content')
  const content = path.join(cwd, 'extra-content')
  fs.mkdirSync(path.join(content, 'maps'), { recursive: true })
  fs.symlinkSync(path.join(original, 'templates'), path.join(content, 'templates'))
  const proving = fs.readFileSync(path.join(original, 'maps/proving.yml'), 'utf8')
  fs.writeFileSync(path.join(content, 'maps/proving.yml'), proving)
  fs.writeFileSync(path.join(content, 'maps/chest.yml'), proving.replace(/^id: proving$/m, 'id: chest').replace(/^name: .*$/m, 'name: 自定义箱图'))
  fs.writeFileSync(path.join(content, 'maps/compact.yml'), proving.replace(/^id: proving$/m, 'id: compact').replace(/^name: .*$/m, 'name: 三行同名图'))
  for (let i = 0; i < 9; i++) {
    fs.writeFileSync(path.join(content, 'maps', `extra${i}.yml`),
      proving.replace(/^id: proving$/m, `id: zone${i}`).replace(/^name: .*$/m, `name: 额外地图${i}`))
  }
  await start(content)
  const b = await login('b')
  await dialog(b, '/cv', '战术终端')
  await expect(b, '/cv queue chest', ['chest'])
  await expect(b, '/cv queue compact', ['compact'])
  await expect(b, '/cv deploy comp', ['compact'])
  const extra = await login('q')
  const initial = await chest(b, '/cv deploy chest', '部署行动')
  await extra.ask('/cv queue zone8 NORMAL', '已加入匹配 zone8 · NORMAL')
  const last = await pick(b, 17, '部署行动')
  assert(label(last, find(last, '额外地图8')).includes('等待 1 人'))
  await extra.ask('/cv cancel', '已取消匹配')
  assert(label(last, 20).includes('常规') && label(last, 40).includes('开始匹配'))
  await unchanged(b, last, () => click(b, initial, 10))
  const selected = await pick(b, find(last, '额外地图8'), '额外地图8')
  assert(label(selected, find(selected, '额外地图8')).includes('✔'))
  const back = await pick(b, 9, '额外地图8')
  await pick(b, find(back, '试验场'), '试验场')
  await b.ask('/cv queue chest', '已加入匹配 chest · NORMAL')
  await b.ask('/cv cancel', '已取消匹配')
  console.log('PASS /cv queue chest still queues a custom map named chest')
  const short = await chest(b, '/cv deploy compact', '部署行动')
  assert.equal(short.inventoryStart, 27)
  await extra.ask('/cv queue zone8 NORMAL', '已加入匹配 zone8 · NORMAL')
  const next = await pick(b, 8, '部署行动')
  assert(label(next, find(next, '额外地图8')).includes('等待 1 人'))
  await extra.ask('/cv cancel', '已取消匹配')
  await unchanged(b, next, () => click(b, short, 1))
  const selectedExtra = await pick(b, find(next, '额外地图8'), '额外地图8')
  assert(label(selectedExtra, find(selectedExtra, '额外地图8')).includes('等待 0 人'))
  const previous = await pick(b, 0, '额外地图8')
  await pick(b, find(previous, '试验场'), '试验场')
  await b.ask('/cv queue compact NORMAL', '已加入匹配 compact · NORMAL')
  await b.ask('/cv cancel', '已取消匹配')
  console.log('PASS compact pages rebuild queue counts and preserve the compact map command')
  await stop()
  console.log('PASS restart restores the dialog default, extra map navigation retains controls and rejects stale pages')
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
