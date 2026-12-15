// Run after :platform:minestom:installDist. Only the private child on 26241 is used.
const assert = require('node:assert/strict')
const { spawn } = require('node:child_process')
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
const port = 26241
const prefix = 'ho' + randomBytes(4).toString('hex')
const clients = new Set()
const nbt = fromBot('prismarine-nbt')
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

async function start () {
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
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

async function stop (crash = false) {
  server.stopping = true
  const child = server.child
  if (crash) assert(child.kill('SIGKILL'))
  else child.stdin.write('stop\n')
  await wait(() => server.closed && !clients.size, 'shutdown', 30000)
  if (crash) assert.equal(child.signalCode, 'SIGKILL')
  else assert.equal(child.exitCode, 0)
}

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(prefix + suffix) + '.json')
}

async function login (suffix) {
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  for (const event of ['window_items', 'set_slot']) bot._client.on(event, packet => {
    const page = bot.currentWindow
    if (page && page.id === packet.windowId) page.revision = packet.stateId
  })
  clients.add(bot)
  bot.lines = []
  bot.dialogs = []
  bot._client.on('show_dialog', packet => bot.dialogs.push(nbt.simplify(packet.dialog.data)))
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
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

async function page (bot, command, title) {
  const index = bot.dialogs.length
  bot.chat(command)
  await wait(() => bot.dialogs.length > index && !bot.dialogs.at(-1).title.text.startsWith('新手指引'), `${command} opens ${title}`)
  const dialog = bot.dialogs.at(-1)
  assert(dialog.title.text.includes(title), JSON.stringify(dialog.title))
  return dialog
}

function button (dialog, label) {
  const click = dialog.actions?.find(a => a.label === label)?.action.command
  assert(click, `Missing ${label}: ${JSON.stringify(dialog.actions)}`)
  return click
}

function seed (suffix) {
  const name = prefix + suffix
  const record = { name, uuid: nameToMcOfflineUUID(name), money: 2000000, level: 6,
    receivedStarter: true, briefed: true, tutorialDone: true, future: { keep: 1 },
    stash: [{ id: 'battery', amount: 1 }, { id: 'copper_coil', amount: 2 },
      { id: 'water_tabs', amount: 3 }, { id: 'tape', amount: 4 }, { id: 'radio', amount: 1 },
      { id: 'battery', amount: 1 }], loadout: { 3: { id: 'battery', amount: 5, future: 9 } },
    seasonId: 'S1', seasonClaimed: [3], seasonXp: 3000 }
  fs.writeFileSync(file(suffix), JSON.stringify(record), { flag: 'wx' })
}

async function twice (bot, token, reply) {
  const index = bot.lines.length, dialogs = bot.dialogs.length
  bot.chat(token)
  bot.chat(token)
  await bot.expect(reply, index)
  await wait(() => bot.dialogs.length > dialogs, 'redraw after commit')
  const refreshed = bot.dialogs.at(-1)
  bot.chat(token)
  await sleep(120)
  assert.equal(bot.lines.slice(index).filter(line => line.includes(reply)).length, 1)
  assert.equal(bot.dialogs.at(-1), refreshed)
  return refreshed
}

async function facility (bot, label) {
  const overview = await page(bot, '/cv hideout', '藏身处')
  return page(bot, button(overview, label), label)
}

async function window (bot, action) {
  const previous = bot.currentWindow
  const ready = new Promise(resolve => bot.once('windowOpen', resolve))
  action()
  await wait(() => bot.currentWindow && bot.currentWindow !== previous, 'inventory window')
  return ready
}

function click (bot, slot) {
  assert(Number.isInteger(bot.currentWindow.revision), 'missing window revision')
  bot._client.write('window_click', { windowId: bot.currentWindow.id, stateId: bot.currentWindow.revision, slot, mouseButton: 0, mode: 0,
    changedSlots: [], cursorItem: null })
}

async function capacity (bot, slot) {
  const index = bot.dialogs.length
  click(bot, slot)
  await wait(() => bot.dialogs.length > index, 'capacity page')
  const current = bot.dialogs.at(-1)
  assert(current.title.text.includes('仓库与安全箱扩容'))
  return current
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  fs.accessSync(launcher, fs.constants.X_OK)
  fs.accessSync(path.join(root, 'build/world-content/maps/proving.yml'))
  cwd = fs.mkdtempSync(path.join(root, 'build/hideout-'))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  seed('a'); seed('b')
  await start()
  let bot = await login('a')
  const other = await login('b')
  const terminal = await page(bot, '/cv', '战术终端')
  const home = await page(bot, button(terminal, '藏身处'), '藏身处')
  const early = await page(bot, button(home, '医疗站'), '医疗站')
  await page(bot, button(early, '建造'), '医疗站')
  await bot.expect('需要发电机 Lv.1')
  const build = button(await facility(bot, '发电机'), '建造')
  other.chat(build)
  await other.ask('status', '大厅')
  assert.equal(other.profile().money, 2000000)
  await twice(bot, build, '发电机 升级到 Lv.1')
  assert.equal(bot.profile().money, 1980000)
  assert.equal(bot.profile().loadout[3].amount, 4)
  assert.equal(bot.profile().loadout[3].future, 9)
  const station = await twice(bot, button(await facility(bot, '医疗站'), '建造'), '医疗站 升级到 Lv.1')
  const before = Date.now()
  const busy = await twice(bot, button(station, '绷带 ×3'), '开始制作')
  const deadline = bot.profile().crafts.medstation.endsAt
  assert(deadline >= before + 600000 && deadline <= Date.now() + 600000)
  await page(bot, button(busy, '领取成品'), '医疗站')
  await bot.expect('暂无已完成的生产')
  await twice(bot, button(await facility(bot, '情报中心'), '建造'), '情报中心 升级到 Lv.1')
  assert.equal(bot.profile().money, 1933500)
  assert.deepEqual(bot.profile().stash, [{ id: 'tape', amount: 1 }])
  assert(!bot.profile().loadout[3])
  console.log('PASS terminal, generator gate, private and repeated actions, ordered debits and production deadline')
  await window(bot, () => bot.chat('/cv stash'))
  await twice(bot, button(await capacity(bot, 52), '仓库扩容 +30'), '仓库扩容至 150 格')
  const shop = await window(bot, () => bot.chat('/cv trader'))
  assert.equal(shop.inventoryStart, 27, 'unreported viewport starts with a short shop')
  const services = await window(bot, () => click(bot, 26))
  assert.equal(services.inventoryStart, 27)
  await twice(bot, button(await capacity(bot, 10), '安全箱升级 +2'), '安全箱升级为 5 格')
  const secure = await window(bot, () => bot.chat('/cv secure'))
  assert(JSON.stringify(secure.title).includes('安全箱 0/5'))
  await capacity(bot, 52)
  const saved = bot.profile()
  assert.equal(saved.money, 1713500)
  assert.equal(saved.stashCapacity, 150)
  assert.equal(saved.secureTier, 2)
  await stop(true)
  assert.deepEqual(JSON.parse(fs.readFileSync(file('a'))), saved)
  console.log('PASS stash, secure and merchant expansion controls and durable debit after forced exit')
  // Simulate a previous rounded-up claim and more than a day offline on the stopped fixture.
  saved.crafts.medstation.endsAt = Date.now() - 1000
  saved.intelSince = Date.now() - 25 * 3600000
  saved.intelRemainder = -1600000
  fs.writeFileSync(file('a'), JSON.stringify(saved))
  await start()
  bot = await login('a')
  await twice(bot, button(await facility(bot, '情报中心'), '领取情报收益'), '领取情报收益 ◈24,000')
  assert.equal(bot.profile().money, 1737500)
  assert.equal(bot.profile().intelRemainder, -1600000)
  const collect = button(await facility(bot, '医疗站'), '领取成品')
  const previous = fs.readFileSync(file('a'))
  const marker = file('a') + '.unsaved'
  fs.writeFileSync(marker, 'test only', { flag: 'wx' })
  bot.chat(collect)
  await wait(() => !clients.has(bot), 'disk error disconnect')
  assert.match(bot.failure?.message, /档案读写失败/)
  assert.deepEqual(fs.readFileSync(file('a')), previous)
  assert(!bot.lines.some(line => line.includes('已领取「绷带」')))
  await stop()
  fs.unlinkSync(marker)
  await start()
  bot = await login('a')
  bot.chat(collect)
  await bot.ask('status', '大厅')
  assert(bot.profile().crafts.medstation)
  await twice(bot, button(await facility(bot, '医疗站'), '领取成品'), '已领取「绷带」')
  await stop(true)
  await start()
  bot = await login('a')
  const final = bot.profile()
  assert.deepEqual(final.mailbox, [{ id: 'bandage', amount: 3 }])
  assert.deepEqual(final.crafts, {})
  assert.deepEqual(final.seasonClaimed, [3])
  assert.deepEqual(final.future, { keep: 1 })
  assert.equal(final.money, 1737500)
  assert.equal(final.intelRemainder, -1600000)
  assert.equal(final.stashCapacity, 150)
  assert.equal(final.secureTier, 2)
  await bot.ask('queue proving', '已加入匹配')
  await bot.ask('hideout', '请回到大厅')
  await bot.expect('行动 #')
  await bot.ask('expand', '请回到大厅')
  await bot.ask('leave confirm', '已放弃本次行动')
  console.log('PASS capped offline intel, failed claim rollback, stale token, one delivery across restart and lobby checks')
  await stop()
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => bot.lines.slice(-7)), server?.log)
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
