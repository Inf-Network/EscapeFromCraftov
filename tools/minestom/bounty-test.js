// node tools/minestom/bounty-test.js after installDist and export_maps.py. Only the spawned host is used.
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
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib/*')
const port = 26271
const prefix = 'mark' + randomBytes(4).toString('hex')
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
  const child = spawn('java', ['-Djava.awt.headless=true', '-cp', lib, 'net.infnetwork.snowball.craftov.minestom.Server'], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    ...require('./spawn-fixture'), CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '5',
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
  if (crash) child.kill('SIGKILL')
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

async function twice (bot, token, reply) {
  const index = bot.lines.length
  bot.chat(token)
  bot.chat(token)
  await bot.expect(reply, index)
  bot.chat(token)
  await bot.ask('status', '大厅')
  assert.equal(bot.lines.slice(index).filter(line => line.includes(reply)).length, 1)
}

async function nearby (bot, target, limit = 2.95) {
  return wait(() => {
    const other = bot.entities[target.entity.id]
    if (other?.uuid !== target._client.uuid || other.position.distanceTo(target.entity.position) > 0.25) return false
    const range = other.position.distanceTo(bot.entity.position)
    return range > 0.8 && range < limit && other
  }, `${bot.username} next to ${target.username}`, 4000)
}

async function primary (bot, target) {
  const other = await nearby(bot, target)
  await bot.lookAt(target.entity.position.offset(0, 1.3, 0), true)
  // Give the normal movement updates time to deliver the new view direction.
  await sleep(120)
  bot.attack(other)
  await sleep(500)
}

function prepare () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  cwd = fs.mkdtempSync(path.join(root, 'build/bounty-'))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import sys,yaml,shutil
src=Path(sys.argv[1])/'build/world-content'
out=Path('content'); (out/'maps').mkdir(parents=True)
data=yaml.safe_load((src/'maps/proving.yml').read_text())
for template in ('craftov_lobby',data['template']):
    shutil.copytree(src/'templates'/template,out/'templates'/template)
data.update(ai=[],bosses=[],containers=[],spawns=[dict(x=x,y=65,z=95.5,group=i) for i,x in enumerate([13.5,15.5,22.5],1)])
(out/'maps/proving.yml').write_text(yaml.safe_dump(data,allow_unicode=True))`, root], { cwd })
  for (const suffix of ['a', 'c', 'f']) {
    const name = prefix + suffix
    fs.writeFileSync(file(suffix), JSON.stringify({ name, uuid: nameToMcOfflineUUID(name), receivedStarter: true,
      rankPoints: suffix === 'a' ? 5000 : 1000, level: 10, briefed: true, tutorialDone: true,
      money: suffix === 'f' ? 9999 : 50000, loadout: { 3: { id: 'gold_bar', amount: 1 } },
      future: { retained: true } }), { flag: 'wx' })
  }
}

async function mark (payer, target, another) {
  const home = await page(payer, '/cv', '战术终端')
  const board = await page(payer, button(home, '悬赏榜'), '悬赏榜')
  const body = JSON.stringify(board.body)
  assert(body.includes('♛ ' + target.username), body)
  assert(!board.actions.some(row => row.label === payer.username))
  const token = button(board, target.username)
  another.chat(token)
  await another.ask('status', '大厅')
  const balance = payer.profile().money
  const previous = target.profile().bounty || 0
  await twice(payer, token, '已追加悬赏')
  assert.equal(payer.profile().money, balance - 10000)
  assert.equal(target.profile().bounty, previous + 10000)
}

async function defeat (a, b, amount, observer) {
  await a.ask('queue proving NORMAL ranked', '已加入匹配')
  await b.ask('queue proving NORMAL', '已加入匹配')
  if (observer) await observer.ask('queue proving NORMAL', '已加入匹配')
  await Promise.all([a, b].map(bot => bot.expect('行动 #')))
  assert.equal(a.profile().activeRaid, b.profile().activeRaid)
  const notice = `本局悬赏 · ${a.username} ◈${amount}`
  await Promise.all([a, b].map(bot => bot.expect(notice)))
  await a.expect(`你身上有 ◈${amount} 的悬赏`)
  if (observer) {
    await observer.expect(notice)
    assert.equal(observer.profile().activeRaid, a.profile().activeRaid)
  }
  await sleep(800)
  for (let n = 0; n < 12 && a.profile().activeRaid; n++) await primary(b, a)
  await b.expect(`领取了 ${a.username} 的悬赏 ◈${amount}`)
  await a.expect('行动中阵亡')
  assert.equal(b.lines.filter(s => s.includes('领取了')).length, 1)
}

async function run () {
  prepare()
  // Use the server's original starter equipment. Fix random contract progress while stopped
  // so a kill cannot also complete a daily objective or grant level-up money.
  await start()
  const fresh = await Promise.all(['b', 'd'].map(login))
  await stop()
  for (const bot of fresh) {
    const record = bot.profile()
    record.level = 10
    record.taskDay = Math.floor((Date.now() - 14400000) / 86400000)
    record.tasks = ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 10 }))
    fs.writeFileSync(file(bot.username.at(-1)), JSON.stringify(record))
  }
  await start()
  let a = await login('a')
  const c = await login('c')
  const poor = await login('f')
  const b = await login('b')
  const board = await page(poor, '/cv bounty', '悬赏榜')
  await twice(poor, button(board, a.username), '块币不足')
  assert.equal(poor.profile().money, 9999)
  await mark(c, a, poor)
  assert.equal(a.profile().bounty, 10000)
  console.log('PASS leaderboard, foreign token, repeated click and insufficient balance')
  const initial = b.profile().money
  await defeat(a, b, '30,000', poor)
  await poor.ask('leave confirm', '已放弃')
  assert(!poor.lines.some(s => s.includes('领取了')))
  assert(!c.lines.some(s => s.includes('领取了')))
  await mark(c, a, poor)
  b.chat('/cv leave confirm')
  b.chat('/cv leave confirm')
  await b.expect('已放弃')
  assert.equal(b.profile().money, initial + 30000)
  assert.equal(b.profile().stats.kills, 1)
  assert.equal(a.profile().bounty, 10000)
  assert.deepEqual(a.profile().future, { retained: true })
  const day = a.profile().houseBountyDay
  assert(day > 0)
  console.log('PASS mixed ranking, initial gear, squad-only feed and later mark survives settlement')
  await stop()
  // Restore only the fixture gear while stopped. Keep the original day, score and remaining mark.
  const target = a.profile()
  target.loadout = { 3: { id: 'gold_bar', amount: 1 } }
  fs.writeFileSync(file('a'), JSON.stringify(target))
  await start()
  const d = await login('d')
  const offline = await page(d, '/cv bounty', '悬赏榜')
  assert(!JSON.stringify(offline.body).includes('♛ ' + d.username), 'offline champion must still own first place')
  a = await login('a')
  const startMoney = d.profile().money
  await defeat(a, d, '10,000')
  await stop(true)
  await start()
  const again = await login('d')
  const back = await login('a')
  assert.equal(again.profile().money, startMoney)
  assert(!again.profile().deployment && !again.profile().activeRaid)
  assert.equal(back.profile().bounty, 10000)
  assert.equal(back.profile().houseBountyDay, day)
  assert.equal(b.profile().money, initial + 30000)
  await stop()
  console.log('PASS offline rank index, daily limit, interrupted claimant reversal and no double payment')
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
