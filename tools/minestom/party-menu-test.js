// Run with the installed distribution and local map templates. No external server is used.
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
const port = 26293
const prefix = 'p' + randomBytes(6).toString('hex')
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
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '4', CRAFTOV_RECONNECT_SECONDS: '5',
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
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  bot.lines = []
  bot.dialogs = []
  bot.links = []
  bot._client.on('system_chat', packet => {
    if (packet.isActionBar) return
    const message = nbt.simplify(packet.content)
    for (const part of message.extra || []) {
      if (part.text === '[接受]' && part.click_event?.action === 'run_command') bot.links.push(part.click_event.command)
    }
  })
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
    bot.chat(cmd)
    return bot.expect(text, from)
  }
  bot.profile = () => JSON.parse(fs.readFileSync(file(suffix), 'utf8'))
  await bot.expect('独立测试档案')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

function button (dialog, label) {
  const action = dialog.actions?.find(a => a.label === label)
  assert(action, `Missing ${label}: ${JSON.stringify(dialog.actions)}`)
  return action.action.command
}

const body = dialog => JSON.stringify(dialog.body)
async function page (bot, cmd, title = '我的小队') {
  const index = bot.dialogs.length
  bot.chat(cmd)
  const dialog = await wait(() => {
    if (bot.failure) throw bot.failure
    return bot.dialogs.length > index && bot.dialogs.at(-1)
  }, `${cmd} opens ${title}`)
  assert(dialog.title.text.includes(title), JSON.stringify(dialog.title))
  if (dialog.title.text.includes('我的小队')) {
    assert(dialog.body.every(row => row.width <= 300))
    const cols = dialog.columns || 2
    assert(cols * Math.max(...dialog.actions.map(a => a.width)) + (cols - 1) * 10 <= 300)
  }
  return dialog
}

async function invite (leader, target, command) {
  const previous = target.links.length
  const mark = target.lines.length
  await leader.ask(command, '已发出邀请')
  await target.expect(leader.username + ' 邀请你加入小队', mark)
  assert.equal(target.links.length, previous + 1)
  const link = target.links.at(-1)
  assert.match(link, /^\/cv party accept [0-9a-f-]{36}$/)
  return link
}

async function exercise (a, b, c, d) {
  const main = await page(a, '/cv', '战术终端')
  const solo = await page(a, button(main, '小队'))
  assert(body(solo).includes('1 · ' + b.username), body(solo))
  const token = button(solo, '邀请 1')
  c.chat(token)
  await c.ask('/cv status', '大厅')
  assert.equal(b.links.length, 0)
  const first = await invite(a, b, token)
  a.chat(token)
  await a.ask('/cv status', '大厅')
  assert.equal(b.links.length, 1)
  const pending = await page(b, '/squad')
  assert(body(pending).includes(a.username) && body(pending).includes('剩余'))
  const replaced = await invite(c, b, `/squad invite ${b.username}`)
  await d.ask(replaced, '没有有效邀请')
  const update = await page(b, button(pending, '接受邀请'))
  assert(body(update).includes(c.username + ' 邀请你加入小队'))
  await b.ask(first, '没有有效邀请')
  const preview = await page(a, '/cv deploy', '部署行动')
  const current = await invite(a, b, `/party invite ${b.username}`)
  const accepted = await page(b, button(await page(b, '/cv party'), '接受邀请'), '2/3')
  assert(body(accepted).includes('队长 · ' + a.username))
  assert(!accepted.actions.some(x => x.label.includes('移除') || x.label.includes('邀请')))
  await b.ask(current, '没有有效邀请')
  await b.ask(`/party invite ${d.username}`, '只有队长')
  await b.ask('/cv queue proving NORMAL', '只有队长')
  const changed = await page(a, button(preview, '开始匹配'), '部署行动')
  assert(body(changed).includes('小队已变化') && body(changed).includes(b.username))
  await a.ask('/cv status', '大厅')
  console.log('PASS terminal, numbered invite, stale and foreign clicks, replaced invitation and menu acceptance')

  const chatLink = await invite(a, c, `/cv party invite ${c.username}`)
  const old = await page(a, '/party', '2/3')
  await c.ask(chatLink, '已加入小队')
  const full = await page(a, button(old, '移除队员 1'), '3/3')
  assert(body(full).includes('小队已变化'))
  assert(body(full).includes('小队已满') && body(full).includes(c.username))
  assert(!full.actions.some(x => x.label.startsWith('邀请 ')))
  const left = await page(a, button(full, '移除队员 2'), '2/3')
  await c.expect('已被移出小队')
  assert(body(left).includes('队员 1 · ' + b.username))
  console.log('PASS chat acceptance, stale removal refused, three-person cap and correct kick target')

  const deferred = await invite(a, d, `/cv party invite ${d.username}`)
  const before = await page(b, '/cv party')
  const mark = b.lines.length
  await a.ask('/cv queue proving NORMAL', '已加入匹配')
  await b.expect('已加入匹配', mark)
  b.chat(button(before, '离开小队'))
  await b.ask('/cv status', '匹配中')
  const locked = await page(a, '/cv party')
  assert.deepEqual(locked.actions.map(x => x.label), ['刷新'])
  await a.ask(`/party kick ${b.username}`, '不能改动小队')
  await d.ask(deferred, '无法加入')
  await Promise.all([a.expect('· proving · 小队'), b.expect('· proving · 小队')])
  assert(a.profile().activeRaid)
  assert.equal(a.profile().activeRaid, b.profile().activeRaid)
  assert(!d.profile().activeRaid)
  await b.ask('/party leave', '请先离开匹配或行动')
  await d.ask('/cv party accept', '无法加入')
  await a.ask('/cv leave confirm', '已放弃本次行动')
  await b.ask('/cv leave confirm', '已放弃本次行动')
  await wait(() => !a.profile().activeRaid && !b.profile().activeRaid, 'return to lobby')
  await sleep(350)
  console.log('PASS queued menu is read-only, stale leave ignored, fixed deployment roster and no late joins')

  await invite(a, c, `/party invite ${c.username}`)
  await c.ask('/party accept', '已加入小队')
  const quit = await page(a, '/cv party', '3/3')
  const alone = await page(a, button(quit, '离开小队'), '1/3')
  await page(a, alone.exit_action.action.command, '战术终端')
  const promoted = await page(b, '/squad', '2/3')
  assert(body(promoted).includes('队长 · ' + b.username))
  await b.ask(`/squad kick ${c.username}`, '已移出队员')
  await page(c, '/party', '1/3')
  console.log('PASS plain commands, menu leave, leader succession, squad alias and back to terminal')
}

async function run () {
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/party-menu-'))
  fs.mkdirSync(path.dirname(file('a')), { recursive: true })
  const suffixes = ['a', 'b', 'c', 'd']
  for (const suffix of suffixes) {
    const name = prefix + suffix
    fs.writeFileSync(file(suffix), JSON.stringify({ name, uuid: nameToMcOfflineUUID(name), receivedStarter: true,
      briefed: true, tutorialDone: true, level: 8, money: 150000, loadout: {}, stash: [] }), { flag: 'wx' })
  }
  await start()
  await exercise(...await Promise.all(suffixes.map(login)))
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
