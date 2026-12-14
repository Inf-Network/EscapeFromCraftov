// Run after installDist and npm ci in tools/bot. Only connects to the local child launched here.
const { spawn, execFileSync } = require('node:child_process')
const { createRequire } = require('node:module')
const { randomBytes } = require('node:crypto')
const { setTimeout: sleep } = require('node:timers/promises')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const root = path.resolve(__dirname, '../..')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const port = 26273
const cwd = fs.mkdtempSync(path.join(root, 'build/replay-'))
let prefix = 'rp' + randomBytes(4).toString('hex')
const clients = new Set()
let server, log = '', failure

async function wait (test, what, timeout = 14000) {
  const end = Date.now() + timeout
  while (Date.now() < end) {
    if (failure) throw failure
    if (server.exitCode != null || server.signalCode != null) throw Error('Server exited')
    const value = test()
    if (value) return value
    await sleep(35)
  }
  throw Error('Timeout: ' + what)
}

async function start () {
  // Only change the two spawn groups and disable random encounters in a private export.
  execFileSync('python3', ['-B', '-c', `
import shutil, sys, yaml
from pathlib import Path
base = Path(sys.argv[1]); out = Path('content'); (out / 'maps').mkdir(parents=True)
data = yaml.safe_load((base / 'maps/proving.yml').read_text())
for template in ['craftov_lobby', data['template']]:
    shutil.copytree(base/'templates'/template, out/'templates'/template)
data.update(spawns=[dict(group=1,x=13.5,y=65,z=95.5,yaw=180),dict(group=2,x=13.5,y=65,z=93.0,yaw=0)],ai=[],bosses=[])
(out/'maps/proving.yml').write_text(yaml.safe_dump(data,allow_unicode=True))
`, path.join(root, 'build/world-content')], { cwd })
  server = spawn(path.join(root, 'platform/minestom/build/install/craftov/bin/craftov'), [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8',
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_CONTENT: 'content'
  } })
  server.on('error', e => { failure = e })
  for (const stream of [server.stdout, server.stderr]) stream.setEncoding('utf8').on('data', chunk => { log += chunk })
  await wait(() => /^Done \(.*\)! Craftov .* 127\.0\.0\.1:26273 maps=\[proving\]/m.test(log), 'own server', 45000)
}

async function login (suffix) {
  const username = prefix + suffix
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, version: '1.21.11', username, auth: 'offline', viewDistance: 'tiny' })
  clients.add(bot)
  bot.lines = []
  bot.cameras = []
  bot.positions = new Set()
  bot._client.on('packet', (p, meta) => {
    if (['sync_entity_position', 'entity_teleport', 'rel_entity_move', 'entity_move_look', 'spawn_entity'].includes(meta.name)) {
      bot.positions.add(p.entityId)
    }
  })
  bot._client.on('camera', packet => bot.cameras.push(packet.cameraId))
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.on('error', e => { failure = e })
  bot.once('end', () => { if (clients.delete(bot)) failure = Error('Unexpected disconnect ' + username) })
  bot.expect = (text, index = 0) => wait(() => bot.lines.slice(index).find(s => s.includes(text)), `${username} ${text}`)
  bot.ask = (cmd, text) => {
    const index = bot.lines.length
    bot.chat(cmd)
    return bot.expect(text, index)
  }
  bot.disconnect = () => { clients.delete(bot); bot.quit() }
  await bot.expect('独立测试档案')
  bot.profile = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')))
  return bot
}

async function side (bot, direction) {
  await bot.look(Math.PI * direction / 2, 0, true)
  bot.setControlState('forward', true)
  await wait(() => Math.abs(bot.entity.position.x - 13.5) >= 3, 'mate separates')
  bot.clearControlStates()
  await sleep(250)
}

async function shift (bot) {
  bot.setControlState('sneak', true)
  await sleep(220)
  bot.setControlState('sneak', false)
  await sleep(180)
}

async function scenario (mode) {
  prefix = 'rp' + randomBytes(4).toString('hex')
  const [victim, first, second, rival] = await Promise.all(['a', 'b', 'c', 'd'].map(login))
  for (const mate of [first, second]) {
    await victim.ask('/party invite ' + mate.username, '已发出邀请')
    await mate.ask('/party accept', '已加入小队')
  }
  for (const p of [victim, rival]) await p.ask('/cv queue proving NORMAL', '已加入匹配')
  for (const p of clients) await p.expect('行动 #')
  await sleep(650)
  await Promise.all([side(first, 1), side(second, -1)])
  const late = await login('e')
  await late.ask('/cv queue proving NORMAL', '已加入匹配')
  await late.expect('行动 #')
  assert.notEqual(late.profile().activeRaid, victim.profile().activeRaid)
  await sleep(500)
  assert(!late.positions.has(victim.entity.id), 'cross-raid movement leaked into a later match')
  assert(!victim.positions.has(late.entity.id), 'late match visible to first match')
  for (let i = 0; i < 20 && victim.profile().activeRaid; ++i) {
    const target = rival.entities[victim.entity.id]
    assert(target, 'victim in original raid')
    await rival.lookAt(target.position.offset(0, 1.3, 0), true)
    await sleep(110)
    rival.attack(target)
    await sleep(520)
  }
  await victim.expect('行动中阵亡')
  await victim.expect('击杀回放')
  const saved = victim.profile()
  assert(!saved.activeRaid && !saved.deployment)
  assert.equal(saved.stats.deaths, 1)
  assert.equal(saved.stats.raids, 1)
  assert.equal(saved.reports.length, 1)
  assert(victim.cameras.some(id => id !== victim.entity.id))
  victim.positions.clear()
  await sleep(350)
  for (const p of [first, second, rival, late]) {
    assert(!victim.entities[p.entity.id], `live entity leaked ${p.username}`)
    assert(!p.entities[victim.entity.id], `camera leaked ${p.username}`)
    assert(!victim.positions.has(p.entity.id), 'received live position in replay')
    assert(!p.positions.has(victim.cameras.at(-1)), 'private camera coordinates leaked')
    assert.deepEqual(p.cameras, [])
  }
  console.log('PASS saved once before playback, private camera, no live or foreign players')
  if (mode === 'disconnect') {
    victim.disconnect()
    await sleep(600)
    const back = await login('a')
    await back.ask('/cv status', '大厅')
    assert.deepEqual(back.cameras, [])
    assert.deepEqual(back.profile(), saved)
    for (const p of [first, second, rival, late]) await p.ask('/cv leave confirm', '已放弃')
    console.log('PASS quit during replay, rejoin lobby without a stale camera or new settlement')
    return
  }
  if (mode !== 'natural') await shift(victim)
  const watching = await victim.expect('正在观战队友')
  const target = watching.includes(first.username) ? first : second
  const next = target === first ? second : first
  assert(watching.includes(target.username))
  await victim.ask('/cv queue proving NORMAL', '正在观战队友')
  await victim.ask('/cv stash', '正在观战队友')
  assert(!victim.positions.has(rival.entity.id), 'live opponent id sent to observer')
  if (mode === 'watch-quit') {
    victim.disconnect()
    await sleep(600)
    const back = await login('a')
    await back.ask('/cv status', '大厅')
    assert.deepEqual(back.cameras, [])
    assert.deepEqual(back.profile(), saved)
    for (const p of [first, second, rival, late]) await p.ask('/cv leave confirm', '已放弃')
    console.log('PASS quit during teammate camera, no automatic return to the raid')
    return
  }
  await target.ask('/cv leave confirm', '已放弃')
  await victim.expect('正在观战队友 ' + next.username)
  console.log('PASS only original teammates, automatic handover', mode)
  if (mode === 'natural') await next.ask('/cv leave confirm', '已放弃')
  else await shift(victim)
  await victim.expect('已返回大厅')
  await victim.ask('/cv status', '大厅')
  assert.equal(victim.cameras.at(-1), victim.entity.id)
  assert.deepEqual(victim.profile(), saved)
  await victim.ask('/cv leave', '已在大厅')
  if (mode !== 'natural') await next.ask('/cv leave confirm', '已放弃')
  for (const p of [rival, late]) await p.ask('/cv leave confirm', '已放弃')
  await wait(() => rival.profile().stats.kills === 1, 'one confirmed kill')
  assert.deepEqual(victim.profile(), saved)
  console.log('PASS camera reset, no double settlement or extra credit')
}

async function run () {
  await start()
  for (const mode of ['skip', 'natural', 'disconnect', 'watch-quit']) {
    const offset = log.length
    await scenario(mode)
    await wait(() => (log.slice(offset).match(/Closed raid /g) || []).length === 2, 'both instances closed')
    for (const bot of clients) bot.disconnect()
    assert(!/ERROR|Exception|Opening replay|Advancing replay/.test(log.slice(offset)), log.slice(offset))
    await sleep(400)
  }
}

run().catch(e => {
  process.exitCode = 1
  console.error(e, [...clients].map(bot => [bot.username, bot.entity?.position, bot.lines.slice(-5)]), log.slice(-3500))
}).finally(async () => {
  for (const bot of clients) bot.disconnect()
  if (server?.pid && server.exitCode == null && server.signalCode == null) {
    server.stdin.write('stop\n')
    await new Promise(resolve => server.once('close', resolve))
  }
  fs.rmSync(cwd, { recursive: true, force: true })
})
