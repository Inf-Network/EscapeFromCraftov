// Run after :platform:minestom:installDist. Only the private child on 26303 is used.
const assert = require('node:assert/strict')
const lootWindow = require('./loot-window')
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
const port = 26303
const modelPack = require('./model-pack')(port)
const prefix = 'da' + randomBytes(4).toString('hex')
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
    ...modelPack.env,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '6',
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

async function stop (failedId) {
  server.stopping = true
  for (const bot of clients) bot.quit()
  await wait(() => !clients.size, 'logout')
  server.child.stdin.write('stop\n')
  await wait(() => server.closed, 'shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
  const errors = server.log.split('\n').filter(line => line.includes(' ERROR ')).map(line => line.split(' - ').at(-1))
  assert.deepEqual(errors, failedId ? [`Settlement failed for ${failedId}`,
    'Could not complete profile flush or shutdown backup'] : [])
  assert.deepEqual(listener(), [])
}

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(prefix + suffix) + '.json')
}

async function login (suffix) {
  assert.deepEqual(listener(), [`p${server.child.pid}`, `n127.0.0.1:${port}`])
  const username = prefix + suffix
  assert(username.length <= 16)
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  const modelsReady = modelPack.attach(bot)
  clients.add(bot)
  bot.lines = []
  bot.dialogs = []
  bot.avatars = []
  bot.on('entitySpawn', e => { if (e.name === 'mannequin') bot.avatars.push(e.id) })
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
  await wait(modelsReady, 'Craftov pack and inventory projection')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

function prepare () {
  cwd = fs.mkdtempSync(path.join(root, 'build/disconnect-avatar-'))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  const fixture = spawnSync('python3', ['-B', '-c', `
import shutil, sys, yaml
from pathlib import Path
base = Path(sys.argv[1]); out = Path('content'); (out / 'maps').mkdir(parents=True)
data = yaml.safe_load((base / 'maps/proving.yml').read_text())
for template in ['craftov_lobby', data['template']]:
    shutil.copytree(base/'templates'/template, out/'templates'/template)
data.update(spawns=[dict(group=1,x=13.5,y=65,z=95.5,yaw=180),dict(group=2,x=13.5,y=65,z=93.0,yaw=0)],containers=[],ai=[],bosses=[])
data['extracts'][0].update(x=8.5,z=95.5,radius=2.0,seconds=2)
(out/'maps/proving.yml').write_text(yaml.safe_dump(data,allow_unicode=True))
`, path.join(root, 'build/world-content')], { cwd, encoding: 'utf8' })
  assert.equal(fixture.status, 0, fixture.stderr)
  for (const suffix of ['a', 'b', 'other', 'stop', 'crash', 'guest', 'view', 'bad', 'near']) {
    const name = prefix + suffix
    const owner = ['a', 'stop', 'crash', 'bad'].includes(suffix)
    const record = { name, uuid: nameToMcOfflineUUID(name), money: 75000, level: 6, rankPoints: 1000,
      receivedStarter: true, briefed: true, tutorialDone: true, autoInsure: owner,
      taskDay: Math.floor((Date.now() - 14400000) / 86400000),
      tasks: ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 10 })),
      loadout: owner ? { 36: { id: 'pack_1', amount: 1, uid: 'pack-' + suffix } } : {},
      secure: owner ? [{ id: 'pocket_watch', amount: 1 }] : [] }
    fs.writeFileSync(file(suffix), JSON.stringify(record), { flag: 'wx' })
  }
}

const models = bot => Object.values(bot.entities).filter(e => e.name === 'mannequin')
const remains = bot => Object.values(bot.entities).filter(e => e.name === 'interaction')
const gear = p => [...Object.values(p.loadout), ...p.secure, ...p.mailbox, ...p.stash, ...p.claims.map(c => c.item)]
const owned = (p, suffix) => gear(p).filter(item => item.uid === 'pack-' + suffix).length

async function disconnect (bot) {
  bot.quit()
  await wait(() => !clients.has(bot), 'client disconnect')
}

async function deploy (...bots) {
  await Promise.all(bots.map(bot => bot.ask('queue proving NORMAL', '行动 #')))
  const raid = bots[0].profile().activeRaid
  assert(raid && bots.every(bot => bot.profile().activeRaid === raid))
  await sleep(400)
  return raid
}

async function extract (bot) {
  const { x, z } = bot.entity.position
  await bot.look(Math.atan2(x - 8.5, z - 95.5), 0, true)
  bot.setControlState('forward', true)
  try { await wait(() => Math.hypot(bot.entity.position.x - 8.5, bot.entity.position.z - 95.5) < 1, 'exit') } finally { bot.clearControlStates() }
  await bot.expect('撤离成功')
  await bot.expect('行动结算')
}

async function presence () {
  let a = await login('a')
  const b = await login('b')
  const other = await login('other')
  const raid = await deploy(a, b)
  assert.notEqual(await deploy(other), raid)
  const initial = a.profile()
  const position = a.entity.position.clone()
  assert.equal(models(b).length, 0)
  await disconnect(a)
  const shell = await wait(() => models(b)[0], 'offline avatar')
  assert.equal(models(b).length, 1)
  assert(shell.position.distanceTo(position) < 0.2)
  assert.equal(remains(b).length, 0)
  assert.equal(models(other).length, 0)
  assert.equal(other.avatars.length, 0)
  assert.deepEqual(a.profile(), initial)
  a = await login('a')
  await a.expect('行动 #')
  await wait(() => !b.entities[shell.id], 'remove old avatar')
  assert(a.entity.position.distanceTo(position) < 0.3)
  assert.deepEqual(a.profile(), initial)
  assert.equal(models(b).length, 0)
  assert.equal(remains(b).length, 0)
  assert.equal(a.profile().activeRaid, raid)
  console.log('PASS one model, original raid only, same position and no new debit on reconnect')
  await disconnect(a)
  const replacement = await wait(() => models(b)[0], 'second offline avatar')
  assert.notEqual(shell.id, replacement.id)
  assert.equal(models(b).length, 1)
  await sleep(900)
  assert.equal(a.profile().activeRaid, raid)
  assert.equal(remains(b).length, 0)
  const body = await wait(() => remains(b)[0], 'committed timeout body')
  assert.equal(models(b).length, 0)
  assert.equal(remains(b).length, 1)
  assert.equal(remains(other).length, 0)
  assert.equal(models(other).length, 0)
  const lost = a.profile()
  assert(!lost.activeRaid && !lost.deployment)
  assert.equal(lost.reports.length, 1)
  assert.equal(lost.reports[0].xp, 0)
  assert.match(lost.reports[0].outcome, /失踪.*断线超时/)
  assert.equal(lost.secure[0].id, 'pocket_watch')
  assert.equal(lost.stats.deaths, 1)
  await b.activateEntityAt(body, body.position.offset(0, 0.25, 0))
  const window = await wait(() => lootWindow.revealed(b.currentWindow), 'body window')
  assert.equal(lootWindow.stacks(window).length, 1)
  assert.equal(window.slots[window.inventoryStart - 1]?.componentMap.get('item_model')?.data, 'craftov:ui/info_take_all')
  assert.equal(window.slots[0].componentMap.get('item_model').data, 'craftov:pack_1')
  await b.clickWindow(0, 0, 0)
  await b.expect('已放入行动背包')
  await wait(() => !b.entities[body.id] && !b.currentWindow, 'one emptied body')
  await extract(b)
  assert.equal(owned(a.profile(), 'a'), 0)
  assert.equal(owned(b.profile(), 'a'), 1)
  const back = await login('a')
  await back.ask('status', '大厅')
  assert.equal(back.profile().reports.length, 1)
  assert.equal(back.profile().secure[0].id, 'pocket_watch')
  assert.equal(owned(back.profile(), 'a'), 0)
  await other.ask('leave confirm', '已放弃')
  console.log('PASS timeout is missing once, secure cell stays, one recoverable stack and no duplicate return')
}

// Reuse the existing replay fixture to reach three different lifecycle boundaries.
async function terminalDisconnect (key) {
  const [victim, mate, rival] = await Promise.all(['v', 'm', 'o'].map(k => login(key + k)))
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
    await sleep(250)
    if (key !== 'watch') {
      const status = await victim.ask('vitals', '生命 ')
      if (key === 'hot' ? !status.includes('生命 100/100') : status.includes('倒地')) break
    }
    await sleep(270)
  }
  if (key === 'watch') {
    await victim.expect('击杀回放')
    victim.setControlState('sneak', true)
    await sleep(220)
    victim.setControlState('sneak', false)
    await victim.expect('正在观战队友')
  } else {
    assert(victim.profile().activeRaid)
    if (key === 'down') await victim.expect('次倒地')
  }
  const count = mate.avatars.length
  const started = Date.now()
  await disconnect(victim)
  await wait(() => !victim.profile().activeRaid, 'death before ordinary reconnect timeout', 4000)
  assert(Date.now() - started < 5000)
  const saved = victim.profile()
  const outcome = { hot: '交战中断线', down: '倒地后断线', watch: '行动中阵亡' }[key]
  assert.equal(saved.reports.length, 1)
  assert(saved.reports[0].outcome.includes(outcome), saved.reports[0].outcome)
  assert.equal(saved.stats.deaths, 1)
  assert.equal(saved.reports[0].xp, 40)
  await rival.expect('已击败 ' + victim.username)
  assert.equal(rival.lines.filter(line => line.includes('已击败 ' + victim.username)).length, 1)
  const back = await login(key + 'v')
  await back.ask('status', '大厅')
  assert.equal(back.dialogs.filter(d => d.title.text === '行动结算').length, 0)
  assert.deepEqual(back.profile().reports, saved.reports)
  assert.equal(mate.avatars.length, count)
  assert.equal(models(mate).length, 0)
  assert.equal(remains(mate).length, 1)
  await rival.ask('leave confirm', '行动结算')
  assert.equal(rival.profile().stats.kills, 1)
  await mate.ask('leave confirm', '行动结算')
  for (const bot of [back, mate, rival]) await disconnect(bot)
  console.log('PASS no extra avatar, one death, one body and one confirmed credit', key)
}

async function interruption (crash) {
  const suffix = crash ? 'crash' : 'stop'
  const [owner, observer] = await Promise.all([login(suffix), login(crash ? 'guest' : 'view')])
  const before = owner.profile()
  await deploy(owner, observer)
  await disconnect(owner)
  await wait(() => models(observer).length === 1, 'avatar before interruption')
  if (crash) {
    server.stopping = true
    assert(server.child.kill('SIGKILL'))
    await wait(() => server.closed && !clients.size, 'crash')
    assert.equal(server.child.signalCode, 'SIGKILL')
  } else await stop()
  await start()
  const back = await login(suffix)
  await back.ask('status', '大厅')
  const p = back.profile()
  assert(!p.activeRaid && !p.deployment)
  assert.equal(p.money, before.money)
  assert.deepEqual(p.loadout, before.loadout)
  assert.deepEqual(p.secure, before.secure)
  assert.equal(owned(p, suffix), 1)
  assert.equal(p.reports.length, 0)
  assert.equal(p.claims.length, 0)
  assert.equal(p.mail.length, 1)
  assert.equal(models(back).length, 0)
  console.log('PASS detached seat void, one letter and no claim after', crash ? 'crash' : 'stop')
}

async function failedTimeout () {
  const [offline, nearby] = await Promise.all([login('bad'), login('near')])
  await deploy(offline, nearby)
  await disconnect(offline)
  await wait(() => models(nearby).length === 1, 'avatar before failed write')
  const bytes = fs.readFileSync(file('bad'))
  const journal = file('bad') + '.unsaved'
  fs.writeFileSync(journal, 'fixture', { flag: 'wx' })
  await wait(() => server.log.includes('Settlement failed for ' + offline._client.uuid), 'offline write failure')
  await wait(() => models(nearby).length === 0, 'failed seat cleanup')
  assert.equal(remains(nearby).length, 0)
  assert.deepEqual(fs.readFileSync(file('bad')), bytes)
  await stop(offline._client.uuid)
  fs.unlinkSync(journal)
  await start()
  const back = await login('bad')
  await back.ask('status', '大厅')
  const recovered = back.profile()
  assert.equal(owned(recovered, 'bad'), 1)
  assert.equal(recovered.reports.length, 0)
  assert.equal(recovered.mail.length, 1)
  assert.equal(recovered.claims.length, 0)
  assert.equal(recovered.secure[0].id, 'pocket_watch')
  console.log('PASS failed offline write publishes no body, original recovers once after restart')
}

async function run () {
  prepare()
  await start()
  await presence()
  for (const key of ['hot', 'down', 'watch']) await terminalDisconnect(key)
  await interruption(false)
  await interruption(true)
  const a = await login('a'), b = await login('b')
  assert.equal(owned(a.profile(), 'a'), 0)
  assert.equal(owned(b.profile(), 'a'), 1)
  assert.equal(a.profile().reports.length, 1)
  await failedTimeout()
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
