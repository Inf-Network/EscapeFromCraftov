// Five offline clients, one fresh Minestom process. Pack replies exercise the UI packets without a download.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { createHash, randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const { simplify } = fromBot('prismarine-nbt')
const host = '127.0.0.1'
const custom = process.argv[2] === '--rank-override'
assert.equal(process.argv.length, custom ? 3 : 2)
const port = custom ? 27265 : 26457
const threshold = custom ? 8 : 3
const prefix = 'ready' + randomBytes(5).toString('hex')
const clients = []
let cwd, server, closed, failure, log = ''

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

async function wait (check, description, timeout = 15000) {
  const until = Date.now() + timeout
  for (;;) {
    if (failure) throw failure
    if (server.exitCode !== null || server.signalCode) throw Error('unexpected server exit')
    const value = check()
    if (value) return value
    if (Date.now() >= until) throw Error(`timeout: ${description}`)
    await sleep(35)
  }
}

async function start () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  assert.deepEqual(listener(), [])
  const hash = createHash('sha1').update(fs.readFileSync(path.join(root, 'build/minestom/pack/craftov.zip'))).digest('hex')
  cwd = fs.mkdtempSync(path.join(root, 'build/party-readiness-'))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  if (custom) fs.writeFileSync(path.join(cwd, 'rank.yml'), `rank: {min-level: ${threshold}}\n`, { flag: 'wx' })
  server = spawn(path.join(root, 'platform/minestom/build/install/craftov/bin/craftov'), [], { cwd, env: {
    ...(custom ? { CRAFTOV_GAME_CONFIG: 'rank.yml' } : {}),
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    JAVA_OPTS: '-Djava.awt.headless=true', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '5',
    CRAFTOV_CONTENT: path.join(root, 'build/world-content'), CRAFTOV_PACK_URL: `http://${host}:${port}/fixture.zip`,
    CRAFTOV_PACK_SHA1: hash, CRAFTOV_PACK_COMPACT_V1_SHA1: hash
  } })
  closed = new Promise(resolve => server.once('close', resolve))
  for (const stream of [server, server.stdin]) stream.on('error', error => { failure = error })
  for (const stream of [server.stdout, server.stderr]) stream.setEncoding('utf8').on('data', chunk => { log += chunk })
  await wait(() => log.includes(`${host}:${port} maps=`), 'own server', 45000)
  assert.deepEqual(listener(), [`p${server.pid}`, `n${host}:${port}`])
}

async function login (suffix, money, level, item, stash = []) {
  const username = prefix + suffix
  const uuid = nameToMcOfflineUUID(username)
  const file = path.join(cwd, 'minestom-data/players', uuid + '.json')
  fs.writeFileSync(file, JSON.stringify({ uuid, name: username, receivedStarter: true, briefed: true, tutorialDone: true,
    money, level, loadout: { 3: item }, stash }), { flag: 'wx' })
  const bot = mineflayer.createBot({ host, port, username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny', logErrors: false })
  clients.push(bot)
  bot.read = () => JSON.parse(fs.readFileSync(file, 'utf8'))
  bot.unpaid = () => {
    assert.equal(bot.read().money, money)
    assert(!bot.read().deployment && !bot.read().activeRaid)
  }
  bot.lines = []
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.on('error', error => { failure = error })
  bot.on('kicked', reason => { failure = Error(JSON.stringify(reason)) })
  bot._client.on('add_resource_pack', packet => {
    for (const result of suffix === 'a' ? [3, 4, 0] : [1]) bot._client.write('resource_pack_receive', { uuid: packet.uuid, result })
  })
  bot._client.on('show_dialog', packet => { bot.page = simplify(packet.dialog.data) })
  bot._client.on('window_items', packet => {
    if (packet.windowId === bot.currentWindow?.id) bot.currentWindow.revision = packet.stateId
  })
  bot.send = action => typeof action === 'string' ? bot.chat(action) : action()
  bot.ask = (action, text) => {
    const mark = bot.lines.length
    bot.send(action)
    return wait(() => bot.lines.slice(mark).find(line => line.includes(text)), text)
  }
  bot.dialog = async (command = '/cv deploy dialog') => {
    const old = bot.page
    bot.chat(command)
    return wait(() => bot.page && bot.page !== old && bot.page, command)
  }
  bot.window = async (action = '/cv deploy chest') => {
    const old = bot.currentWindow
    bot.send(action)
    return wait(() => bot.currentWindow && bot.currentWindow !== old && Number.isInteger(bot.currentWindow.revision) && bot.currentWindow, 'window')
  }
  bot.click = (slot, w = bot.currentWindow) => () => bot._client.write('window_click', {
    windowId: w.id, stateId: w.revision, slot, mouseButton: 0, mode: 0, changedSlots: [], cursorItem: null
  })
  await wait(() => log.includes(`player=${username} status=`) && bot.lines.some(line => line.includes('独立测试档案')), 'login and pack')
  return bot
}

const label = (w, slot) => JSON.stringify(w.slots[slot]?.components)
const button = (page, name) => page.actions.find(x => x.label === name).action.command
function privateLeaderView (text) {
  assert.doesNotMatch(text, /(?:◈|战备 )(?:993,?247|21,?743|5,?400|73,?400|136,?000)|电路板|余额不足|入场至少需要/)
}

async function moveGold (b, take) {
  const w = await b.window('/cv stash')
  const slot = w.slots.findIndex((item, i) => item && (i < w.inventoryStart) === take && label(w, i).includes('金条'))
  assert(slot >= 0)
  const changed = await b.window(b.click(slot, w))
  await wait(() => b.read().stash.some(item => item.id === 'gold_bar') !== take, 'durable loadout change')
  b.closeWindow(changed)
}

async function soloRank (bot, level) {
  const ready = level >= threshold
  const rank = `排位赛需要账号等级 ${threshold}`
  const gate = `本人等级 ${level} · ${ready ? '已达到' : '未达到'}`
  const status = ready ? '本人就绪' : '本人未就绪'
  const preview = text => {
    assert(text.includes(rank), text.slice(0, 240))
    assert(text.includes(gate), text.slice(0, 240))
    assert(text.includes('排位不影响匹配池'))
  }
  const dialog = await bot.dialog()
  preview(JSON.stringify(dialog))
  const full = await bot.window()
  preview(label(full, 32))
  assert(full.slots[32].removedComponents.some(c => c.type === 'attribute_modifiers'))
  const ranked = await bot.window(bot.click(32))
  assert(label(ranked, 42).includes(status))
  preview(label(ranked, 32))
  const details = await bot.ask(bot.click(42), status)
  if (!ready) assert(details.includes(rank))
  const active = await bot.dialog()
  assert(JSON.stringify(active.body).includes(status))
  const compact = await bot.window('/cv deploy compact')
  assert.equal(compact.inventoryStart, 27)
  preview(label(compact, 14))
  assert(compact.slots[14].removedComponents.some(c => c.type === 'attribute_modifiers'))
  assert(label(compact, 20).includes(status))
  if (!ready) {
    await bot.ask(bot.click(22), rank)
    assert(!bot.lines.some(line => line.includes('已加入匹配')))
    bot.unpaid()
    await bot.window('/cv deploy compact')
  }
  const casual = await bot.window(bot.click(14))
  assert.doesNotMatch(label(casual, 20), /就绪/)
  bot.closeWindow(casual)
  bot.unpaid()
}

async function soloNeedsCash (bot) {
  await bot.window()
  await bot.window(bot.click(22)) // Confidential costs 32,000; this Lv.8 account has 21,743.
  const gate = await bot.window(bot.click(32))
  assert(label(gate, 32).includes('本人等级 8 · 已达到'))
  assert.match(label(gate, 42), /本人未就绪/)
  const rejection = '余额不足，入场费为 ◈32000'
  await bot.ask(bot.click(42), '本人未就绪 · ' + rejection)
  await bot.window()
  await bot.ask(bot.click(40), rejection)
  bot.unpaid()
  await bot.window()
  await bot.window(bot.click(32))
  const normal = await bot.window(bot.click(20))
  bot.closeWindow(normal)
  console.log('PASS enough levels but insufficient funds still blocks a solo signup')
}

async function run () {
  await start()
  const gold = { id: 'gold_bar', amount: 1 }
  const a = await login('a', 678921, 8, gold)
  const b = await login('b', 993247, 1, { id: 'circuit', amount: 3 }, [gold])
  const c = await login('c', 21743, 8, { id: 'gold_bar', amount: 2 })
  await soloRank(a, 8)
  await soloRank(b, 1)
  await soloNeedsCash(c)
  console.log('PASS solo level gate', threshold, 'in both dialogs and five/three rows, no fees')
  await a.window()
  const solo = await a.window(a.click(22))
  for (const mate of [b, c]) {
    await a.ask('/party invite ' + mate.username, '已发出邀请')
    await mate.ask('/party accept', '已加入小队')
  }
  const changed = await a.window(a.click(40, solo))
  assert.match(label(changed, 38), /小队已变化/)
  assert.match(label(changed, 42), /未就绪 2 人/)
  assert.match(label(changed, 40), /未就绪 2 人/)
  privateLeaderView([38, 40, 42].map(i => label(changed, i)).join(''))
  const painted = await a.dialog()
  assert.match(JSON.stringify(painted), /craftov:panel/)
  assert.match(JSON.stringify(painted.body), /未就绪 2 人/)
  privateLeaderView(JSON.stringify(painted))
  assert.equal(painted.body.length, 2)
  console.log('PASS packed dialog and chest, two blocked members, roster reconfirmation, private card and hover')

  const plain = await b.dialog(button(await b.dialog(), '机密'))
  assert.equal(plain.body.length, 4)
  assert.match(JSON.stringify(plain.body), /本人未就绪/)
  assert.doesNotMatch(JSON.stringify(plain), /craftov:panel|未就绪 2 人|(?:◈|战备 )(?:678,?921|21,?743|136,?000)/)
  await b.ask(button(plain, '查看报价'), '战备值 ◈5400，入场至少需要 ◈60000')
  await c.window()
  const unpaid = await c.window(c.click(22))
  assert.match(label(unpaid, 42), /本人未就绪/)
  assert.doesNotMatch(label(unpaid, 42), /678,?921|993,?247/)
  await c.ask(c.click(42), '本人未就绪 · 余额不足，入场费为 ◈32000')
  await a.window()
  const ranked = await a.window(a.click(32))
  assert.match(label(ranked, 42), /未就绪 2 人/)
  privateLeaderView(await a.ask(a.click(40), '未就绪 2 人'))
  privateLeaderView(await a.ask('/cv queue rustport CONFIDENTIAL', '未就绪 2 人'))
  for (const bot of clients) bot.unpaid()
  console.log('PASS plain dialog and chest personal checks, one count per member, no fee or peer details on refusal')

  await moveGold(b, true)
  const updated = await a.window()
  assert.match(label(updated, 42), /未就绪 2 人/)
  const casual = await a.window(a.click(32))
  assert.match(label(casual, 42), /未就绪 1 人/)
  await c.ask('/party leave', '已离开小队')
  const ready = await a.window(a.click(40, casual))
  assert.match(label(ready, 38), /小队已变化/)
  assert(!label(ready, 38).includes(c.username))
  assert.match(label(ready, 42), /全员就绪/)
  assert.match(JSON.stringify((await b.dialog()).body), /本人就绪/)
  const rankPage = await b.dialog(button(b.page, '排位赛'))
  await b.ask(button(rankPage, '查看报价'), `本人未就绪 · 排位赛需要账号等级 ${threshold}`)
  await moveGold(b, false)
  privateLeaderView(await a.ask(a.click(40, ready), '未就绪 1 人'))
  await moveGold(b, true)
  const rankError = await a.ask('/cv queue rustport CONFIDENTIAL ranked', `排位赛需要账号等级 ${threshold}`)
  assert(rankError.includes(a.username) && rankError.includes(b.username) && !rankError.includes('尚未达到'))
  privateLeaderView(rankError)
  assert(!clients.some(bot => bot.lines.some(line => line.includes('已加入匹配'))))
  console.log('PASS loadout, rank and party changes, stale ready page cannot enqueue, no named reason')

  const boundary = await login('e', 450000, 7, gold)
  await soloRank(boundary, 7)
  const terminal = await boundary.dialog('/cv menu dialog')
  const panel = JSON.stringify(await boundary.dialog(button(terminal, '排位战绩')))
  assert(panel.includes(custom ? '排位需 Lv.8' : '可报名排位'))
  await boundary.ask('/cv queue rustport NORMAL solo ranked nofill', custom ? '排位赛需要账号等级 8' : '已加入匹配')
  if (!custom) await boundary.ask('/cv cancel', '已取消匹配')
  boundary.unpaid()
  console.log('PASS level 7 signup and rank panel', custom ? 'rejected at 8' : 'accepted at 3, cancelled before charge')

  const d = await login('d', 32000, 1, gold)
  await d.ask('/cv queue rustport CONFIDENTIAL trio casual fill', '自动补位')
  const confirmed = await a.window()
  assert.match(label(confirmed, 42), /全员就绪/)
  assert.match(label(confirmed, 38), /小队 2 人/)
  assert(!label(confirmed, 38).includes(d.username))
  await a.ask(a.click(40), '已加入匹配 rustport · CONFIDENTIAL')
  const queued = await a.window()
  assert.match(label(queued, 40), /取消匹配/)
  assert.doesNotMatch(label(queued, 42), /就绪/)
  await b.ask('/cv cancel', '已取消匹配')
  await d.ask('/cv status', '匹配中')
  for (const bot of clients) bot.unpaid()
  const again = await a.window()
  assert.match(label(again, 42), /全员就绪/)
  await a.ask(a.click(40), '自动补位')
  const team = [a, b, d]
  const squad = bot => bot.lines.join('\n').match(/行动 #\d+ · rustport · 小队 \d+/)?.[0]
  await wait(() => team.every(squad), 'paid launch', 30000)
  assert.equal(new Set(team.map(squad)).size, 1)
  assert(a.read().activeRaid && team.every(bot => bot.read().activeRaid === a.read().activeRaid))
  assert.equal(a.read().money, 678921 - 32000)
  assert.equal(b.read().money, 993247 - 32000)
  assert.equal(d.read().money, 0)
  c.unpaid()
  console.log('PASS separate fill survives duo cancellation, same squad on fresh signup, entry charged once per player at launch')
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, clients.map(bot => bot.lines.slice(-5)), log.slice(-1300))
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server) {
    const kill = setTimeout(() => server.kill('SIGKILL'), 20000)
    if (server.stdin.writable) server.stdin.end('stop\n')
    await closed
    clearTimeout(kill)
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
  if (!process.exitCode) {
    assert.equal(server.exitCode, 0)
    assert.deepEqual(listener(), [])
    console.log('PASS isolated server stopped and port released')
  }
})
