// Run after :platform:minestom:installDist. Only the private child on 26422 is used.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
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
const port = 26422
const prefix = 'rec' + randomBytes(4).toString('hex')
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

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

async function start () {
  assert.deepEqual(listener(), [])
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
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
      run.log += data
      if (stream === child.stdout) run.stdout += data
    })
  }
  await wait(() => run.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`)), 'own server', 45000)
}

async function stop () {
  server.stopping = true
  for (const bot of clients) bot.quit()
  await wait(() => !clients.size, 'logout')
  server.child.stdin.write('stop\n')
  await wait(() => server.closed, 'shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
  const errors = server.log.split('\n').filter(line => line.includes(' ERROR ')).map(line => line.split(' - ').at(-1))
  assert.deepEqual(errors, [])
  assert.deepEqual(listener(), [])
}

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(prefix + suffix) + '.json')
}

async function login (suffix) {
  assert.deepEqual(listener(), [`p${server.child.pid}`, `n127.0.0.1:${port}`])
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

function prepare () {
  cwd = fs.mkdtempSync(path.join(root, 'build/raid-recap-'))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  const fixture = spawnSync('python3', ['-B', '-c', `
import shutil, sys, yaml
from pathlib import Path
base = Path(sys.argv[1]); out = Path('content'); (out / 'maps').mkdir(parents=True)
data = yaml.safe_load((base / 'maps/proving.yml').read_text())
for template in ['craftov_lobby', data['template']]:
    shutil.copytree(base/'templates'/template, out/'templates'/template)
data.update(spawns=[dict(group=1,x=13.5,y=65,z=95.5,yaw=180),dict(group=2,x=13.5,y=65,z=93.0,yaw=0)],ai=[],bosses=[])
data['extracts'][0].update(x=8.5,z=95.5,radius=2.0,seconds=2)
(out/'maps/proving.yml').write_text(yaml.safe_dump(data,allow_unicode=True))
`, path.join(root, 'build/world-content')], { cwd, encoding: 'utf8' })
  assert.equal(fixture.status, 0, fixture.stderr)
}

const results = bot => bot.dialogs.filter(d => d.title.text === '行动结算')
async function result (bot, count = 1) {
  await wait(() => results(bot).length >= count, `${bot.username} settlement dialog`)
  assert.equal(results(bot).length, count)
  return results(bot).at(-1)
}

function summary (dialog) {
  assert.deepEqual(dialog.actions.slice(0, 3).map(button => button.label), ['打开仓库', '个人战报', '再来一局'])
  assert(dialog.actions.length <= 6)
  const body = [dialog.body].flat()
  assert.equal(body.length, 1)
  assert.equal(body[0].width, 288)
  const contents = body[0].contents
  return [contents.text, ...contents.extra.map(line => line.text ?? line)].join('')
}

async function recap (bot, dialog) {
  const lines = summary(dialog)
  let action = dialog.actions.find(button => button.label === '受伤记录')
  if (!action) {
    assert(lines.endsWith('本局受伤记录 · 无'))
    return lines.slice(lines.indexOf('本局受伤记录'))
  }
  const rows = []
  for (let i = 1; action; i++) {
    assert(i <= 3)
    const from = bot.dialogs.length
    bot.chat(action.action.command)
    await wait(() => bot.dialogs.length > from, 'recap page')
    dialog = bot.dialogs.at(-1)
    assert(dialog.title.text.startsWith(`受伤记录 · ${i}/`))
    const block = [dialog.body].flat()[0]
    assert.equal(block.width, 288)
    const [label, ...entries] = (block.contents.text ?? block.contents).split('\n')
    assert(label.startsWith('本局受伤记录'))
    assert(entries.length > 0 && entries.length <= 5)
    if (i === 1) rows.push(label)
    rows.push(...entries)
    action = dialog.actions?.find(button => button.label === '下一页')
  }
  const back = dialog.exit_action ?? dialog.action
  bot.chat(back.action.command)
  await result(bot, 2)
  return rows.join('\n')
}

function checkOrder (text) {
  const rows = text.split('\n').slice(1)
  assert(rows.length > 1 && rows.length <= 12, text)
  let previous = -1
  for (const [i, row] of rows.entries()) {
    const stamp = /^(\d+):(\d\d) /.exec(row)
    assert(stamp, row)
    const seconds = Number(stamp[1]) * 60 + Number(stamp[2])
    assert(seconds >= previous, text)
    previous = seconds
    assert.equal(row.includes('末次'), i === rows.length - 1, text)
  }
  assert(rows.some(row => row.includes('干员交战') && row.includes('生命')), text)
  assert(rows.some(row => row.endsWith(' · 倒地')), text)
  assert(rows.at(-1).endsWith('→ 阵亡'), text)
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  fs.accessSync(launcher, fs.constants.X_OK)
  prepare()
  await start()
  const [victim, mate, rival] = await Promise.all(['v', 'm', 'o'].map(login))
  await victim.ask(`party invite ${mate.username}`, '已发出邀请')
  await mate.ask('party accept', '已加入小队')
  await victim.ask('queue proving NORMAL', '已加入匹配')
  await rival.ask('queue proving NORMAL', '已加入匹配')
  for (const bot of [victim, mate, rival]) await bot.expect('行动 #')
  await sleep(600)
  await mate.look(-Math.PI / 2, 0, true)
  mate.setControlState('forward', true)
  try { await wait(() => mate.entity.position.x > 16.5, 'separate teammate') } finally { mate.clearControlStates() }
  for (let n = 0; n < 20 && victim.profile().activeRaid; ++n) {
    const target = rival.entities[victim.entity.id]
    assert(target)
    await rival.lookAt(target.position.offset(0, 1.3, 0), true)
    await sleep(110)
    rival.attack(target)
    await sleep(520)
  }
  await victim.expect('行动中阵亡')
  await victim.expect('击杀回放')
  assert.equal(results(victim).length, 0)
  victim.setControlState('sneak', true)
  await sleep(220)
  victim.setControlState('sneak', false)
  await victim.expect('正在观战队友')
  assert.equal(victim.profile().reports.length, 1)
  assert.equal(results(victim).length, 0)
  assert.equal(results(mate).length, 0)
  assert.equal(results(rival).length, 0)
  victim.chat('/cv leave')
  const page = await result(victim)
  const text = await recap(victim, page)
  checkOrder(text)
  assert(JSON.stringify(page.body).includes('击败者 · ' + rival.username))
  assert(!text.includes(mate.username))
  const saved = victim.profile()
  assert(!JSON.stringify(saved).includes('本局受伤记录'))
  assert(!saved.recap && !saved.reports[0].recap)
  assert.equal(saved.stats.deaths, 1)
  assert(!saved.activeRaid && !saved.deployment)
  const returned = await result(victim, 2)
  assert.equal(summary(returned), summary(page))
  victim.chat(returned.exit_action.action.command)
  await victim.ask('status', '大厅')
  assert.deepEqual(victim.profile(), saved)
  console.log('PASS owner-only recap after replay and spectating, original attribution, one committed result\n' + text)

  for (const bot of [mate, rival]) {
    await bot.ask('leave confirm', '已放弃')
    const other = await result(bot)
    assert.equal(await recap(bot, other), '本局受伤记录 · 无')
    bot.chat(other.exit_action.action.command)
    await bot.ask('status', '大厅')
  }
  await victim.ask('queue proving NORMAL', '行动 #')
  await sleep(450)
  await victim.look(Math.PI / 2, 0, true)
  victim.setControlState('forward', true)
  try { await wait(() => Math.abs(victim.entity.position.x - 8.5) < 0.9, 'walk to exit') } finally { victim.clearControlStates() }
  const win = await result(victim, 3)
  assert(JSON.stringify(win.body).includes('撤离成功'))
  assert.equal(await recap(victim, win), '本局受伤记录 · 无')
  assert.equal(victim.profile().reports.length, 2)
  assert.equal(victim.profile().stats.deaths, 1)
  assert.equal(victim.profile().stats.extracts, 1)
  console.log('PASS no history on teammate or opponent pages and a clean extraction in the next raid')
  await stop()
  console.log('PASS clean shutdown on loopback', port)
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => bot.lines.slice(-7)), server?.log.slice(-3200))
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
