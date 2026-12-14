// node tools/minestom/escort-test.js after installDist and export_maps.py. Only the spawned host is used.
const assert = require('node:assert/strict')
const { spawn, execFileSync } = require('node:child_process')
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
const port = 26270
const prefix = 'ec' + randomBytes(4).toString('hex')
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
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: 'content'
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

function task (kind, target, reward, extra = {}) {
  return { kind, target, progress: 0, reward, xp: 300 + Math.floor(reward / 40), done: false, ...extra }
}

function seed (suffix, fields = {}) {
  const name = prefix + suffix
  fs.writeFileSync(file(suffix), JSON.stringify({
    name, uuid: nameToMcOfflineUUID(name), receivedStarter: true, briefed: true, tutorialDone: true, money: 150000, level: 8,
    seasonId: 'S1', seasonXp: 3000, taskDay: Math.floor((Date.now() - 14400000) / 86400000),
    tasks: [task('SEARCH', 2, 1800), task('EXTRACT', 10, 70000), task('PLAYER_KILL', 2, 32000)],
    loadout: { 3: { id: 'gold_bar', amount: 1 } }, ...fields
  }), { flag: 'wx' })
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

async function extract (bot) {
  const mark = bot.lines.length
  const { x, z } = bot.entity.position
  await bot.look(Math.atan2(x - 106.5, z - 8.5), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - 106.5, bot.entity.position.z - 8.5) < 1.2, 'walk to exit')
  } finally { bot.clearControlStates() }
  await bot.expect('行动结算', mark)
  assert.equal(bot.profile().activeRaid ?? null, null)
}

async function post (a, value = 20000) {
  const hall = await page(a, '/cv escort', '护航大厅')
  const posted = await page(a, button(hall, '发布 ◈' + value), '护航大厅')
  return posted.actions.find(action => action.label.startsWith('取消 #')).label.split('#')[1]
}
async function sign (bot, id) {
  const hall = await page(bot, '/cv escort', '护航大厅')
  await page(bot, button(hall, '接取 #' + id), '护航大厅')
  await bot.expect('已接取')
}
async function queue (a, ...guards) {
  for (const bot of [a, ...guards]) bot.lines.length = 0
  a.chat('/cv queue contract NORMAL')
  await Promise.all([a, ...guards].map(bot => bot.expect('· contract · 小队')))
  assert(a.profile().activeRaid)
  assert(guards.every(g => g.profile().activeRaid === a.profile().activeRaid))
}
async function disconnect (bot) {
  bot.quit()
  await wait(() => !clients.has(bot), 'disconnect')
  await sleep(350)
}
async function lobby () {
  const [a, b, c] = await Promise.all(['a', 'b', 'c'].map(login))
  const home = await page(a, '/cv', '战术终端')
  const hall = await page(a, button(home, '护航大厅'), '护航大厅')
  assert.equal(hall.actions.filter(x => x.label.startsWith('发布')).length, 4)
  const token = button(hall, '发布 ◈20000')
  b.chat(token)
  a.chat(token)
  a.chat(token)
  await a.expect('护航委托已发布')
  await a.ask('status', '大厅')
  assert.equal(a.profile().money, 130000)
  assert.equal(a.profile().escortEscrow, 20000)
  assert.equal(b.profile().money, 150000)
  const id = a.dialogs.at(-1).actions.find(x => x.label.startsWith('取消 #')).label.split('#')[1]
  await a.ask('escort accept ' + id, '不能接取自己的')
  await sign(b, id)
  await b.ask('escort accept ' + id, '已经接取')
  await b.ask('escort create 50000', '正在护航')
  await b.ask('party leave', '已离开小队')
  await sign(b, id)
  await a.ask('party kick ' + b.username, '已移出队员')
  await sign(c, id)
  await a.ask('queue contract NORMAL', '已加入匹配')
  const queued = a.lines.length
  a.chat('/cv escort cancel')
  a.chat('/cv cancel')
  await a.expect('取消匹配', queued)
  await a.expect('已取消匹配', queued)
  assert.equal(a.profile().escortEscrow, 20000)
  a.chat('/cv escort cancel')
  a.chat('/cv escort cancel')
  await a.expect('委托已取消')
  assert.equal(a.profile().money, 150000)
  assert.equal(a.profile().escortEscrow, 0)
  await b.ask('escort create 250000', '块币不足')
  await b.ask('escort create 0', '请选择')
  console.log('PASS terminal, double and foreign clicks, leave, kick, queue exclusion, single refund')
  await stop()
}
async function outcome (success) {
  const key = success ? 's' : 'f'
  let [a, b, c] = await Promise.all(['a', 'b', 'c'].map(k => login(key + k)))
  const id = await post(a, 50000)
  await sign(b, id)
  await sign(c, id)
  await queue(a, b, c)
  const raid = a.profile().activeRaid
  await disconnect(a)
  a = await login(key + 'a')
  await a.expect('· contract · 小队')
  assert.equal(a.profile().activeRaid, raid)
  await extract(b)
  await b.ask('party leave', '已离开小队')
  await b.ask('escort create 20000', '老板这局结束后')
  await disconnect(b)
  if (success) await extract(a)
  else {
    a.chat('/cv leave confirm')
    a.chat('/cv leave confirm')
    await a.expect('行动结算')
  }
  const each = success ? 25000 : 7500
  await c.expect(success ? '护航成功' : '护航失败')
  assert.equal(a.profile().money, 150000 - 2 * each)
  assert.equal(a.profile().escortEscrow, 0)
  for (const guard of [b, c]) {
    assert.equal(guard.profile().stats.escort_income, each)
    assert.equal(guard.profile().money, 150000 + each)
  }
  assert(c.profile().activeRaid)
  await stop(true)
  await start()
  for (const suffix of ['a', 'b', 'c']) {
    const saved = (await login(key + suffix)).profile()
    assert(!saved.activeRaid)
    assert.equal(saved.escortEscrow, 0)
    if (suffix !== 'a') {
      assert.equal(saved.stats.escort_income, each)
      assert.equal(saved.money, 150000 + each)
    } else assert.equal(saved.money, 150000 - 2 * each)
  }
  console.log('PASS client reconnect, locked early escort, offline and active payouts through crash', { success, each })
  await stop()
}
async function voided (crash) {
  const key = crash ? 'k' : 'v'
  const a = await login(key + 'a'), b = await login(key + 'b')
  await sign(b, await post(a))
  await queue(a, b)
  await stop(crash)
  for (let i = 0; i < 2; i++) {
    await start()
    for (const suffix of ['a', 'b']) {
      const p = (await login(key + suffix)).profile()
      assert.equal(p.money, 150000)
      assert.equal(p.escortEscrow, 0)
      assert.equal(p.stats.escort_income ?? 0, 0)
      assert.equal(p.mail.length, 1)
      assert(!p.activeRaid)
    }
    await stop()
  }
  console.log('PASS void returns escrow and one compensation, no payout after two restarts', crash ? 'crash' : 'stop')
}
async function openRecovery (crash) {
  const key = crash ? 'r' : 'n'
  const a = await login(key + 'a')
  const b = await login(key + 'b')
  const id = await post(a)
  await disconnect(a)
  await b.ask('escort accept ' + id, '委托人不在线')
  const back = await login(key + 'a')
  assert.equal(back.profile().escortEscrow, 20000)
  await back.ask('escort create 50000', '已经发布')
  await disconnect(back)
  await stop(crash)
  assert.equal(a.profile().escortEscrow, crash ? 20000 : 0)
  for (let i = 0; i < 2; i++) {
    await start()
    const restored = (await login(key + 'a')).profile()
    assert.equal(restored.escortEscrow, 0)
    assert.equal(restored.money, 150000)
    assert.equal(restored.mail.length, 0)
    await stop()
  }
  console.log('PASS offline open contract survives logout and refunds once on', crash ? 'restart after crash' : 'stop')
}

async function missing () {
  const [a, b] = await Promise.all(['ma', 'mb'].map(login))
  await sign(b, await post(a))
  await queue(a, b)
  await disconnect(a)
  await b.expect('护航失败')
  assert.equal(b.profile().money, 156000)
  assert.equal(b.profile().stats.escort_income, 6000)
  assert.equal(a.profile().money, 144000)
  assert.equal(a.profile().escortEscrow, 0)
  await extract(b)
  assert.equal(b.profile().money, 156000)
  assert.equal(b.profile().stats.escort_income, 6000)
  assert(b.profile().luck.raids[0].coop >= 1)
  console.log('PASS missing client, one failure payout, escort exit and cooperation')
  await stop()
}

async function blockedRecipient () {
  const [a, b] = await Promise.all(['xa', 'xb'].map(login))
  await sign(b, await post(a))
  await queue(a, b)
  const before = fs.readFileSync(file('xa'))
  const marker = file('xb') + '.unsaved'
  fs.writeFileSync(marker, 'private fixture', { flag: 'wx' })
  a.chat('/cv leave confirm')
  await wait(() => !clients.has(a), 'client refused unsafe settlement')
  assert.match(a.failure.message, /档案读写失败/)
  assert.deepEqual(fs.readFileSync(file('xa')), before)
  assert.equal(b.profile().stats.escort_income ?? 0, 0)
  assert(!b.lines.some(line => line.includes('护航失败')))
  fs.unlinkSync(marker)
  await assert.rejects(login('xa'), /档案读写失败/)
  // The uncertain client balance is recoverable only from disk. The guard must already be free.
  await b.ask('leave confirm', '行动结算')
  await b.ask('status', '大厅')
  await post(b)
  await b.ask('escort cancel', '委托已取消')
  assert.equal(b.profile().money, 150000)
  assert.equal(a.profile().escortEscrow, 20000)
  await stop(true)
  await start()
  for (const who of ['xa', 'xb']) {
    const saved = (await login(who)).profile()
    assert.equal(saved.money, 150000)
    assert.equal(saved.escortEscrow, 0)
    assert.equal(saved.stats.escort_income ?? 0, 0)
    assert.equal(saved.mail.length, who === 'xa' ? 1 : 0)
  }
  console.log('PASS guard free to post after failed settlement, unreadable recipient blocks client settlement, no partial pay, reboot restores escrow')
  await stop()
}

async function run () {
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/escort-'))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import shutil, sys, yaml
src=Path(sys.argv[1]); dest=Path('content'); (dest/'maps').mkdir(parents=True)
data=yaml.safe_load((src/'maps/proving.yml').read_text())
for name in ['craftov_lobby',data['template']]:
    shutil.copytree(src/'templates'/name, dest/'templates'/name)
point=next(e for e in data['extracts'] if e['type']=='ALWAYS')
point.update(x=106.5, y=65, z=8.5, seconds=1, radius=1.5, chance=1)
data.update(id='contract',test=False,spawns=[dict(group=g,x=106.5,y=65,z=13.5) for g in (1,2)],extracts=[point],ai=[],bosses=[],switches=[],containers=[])
(dest/'maps/contract.yml').write_text(yaml.safe_dump(data,allow_unicode=True))
`, path.join(root, 'build/world-content')], { cwd })
  for (const key of ['', 's', 'f', 'v', 'k', 'r', 'n', 'm', 'x']) for (const suffix of ['a', 'b', 'c']) seed(key + suffix)
  await start()
  await missing()
  await start()
  await blockedRecipient()
  for (const crash of [false, true]) { await start(); await openRecovery(crash) }
  await start()
  await lobby()
  for (const success of [true, false]) { await start(); await outcome(success) }
  for (const crash of [false, true]) { await start(); await voided(crash) }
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
