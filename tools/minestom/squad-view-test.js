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
const port = 26393
const cwd = fs.mkdtempSync(path.join(root, 'build/squad-view-'))
const prefix = 'sv' + randomBytes(4).toString('hex')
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
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    JAVA_OPTS: '-Djava.awt.headless=true', CRAFTOV_RECONNECT_SECONDS: '20', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_CONTENT: 'content'
  } })
  server.on('error', e => { failure = e })
  server.stdin.on('error', e => { failure = e })
  for (const stream of [server.stdout, server.stderr]) stream.setEncoding('utf8').on('data', chunk => { log += chunk })
  await wait(() => /^Done \(.*\)! Craftov .* 127\.0\.0\.1:26393 maps=\[proving\]/m.test(log), 'own server', 45000)
}

async function login (suffix) {
  const username = prefix + suffix
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, version: '1.21.11', username, auth: 'offline', viewDistance: 'tiny' })
  clients.add(bot)
  bot.lines = []
  observe(bot)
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

function observe (bot) {
  const teams = bot.squadTeams = new Map()
  bot.flags = new Map()
  bot.everLit = new Set()
  bot.names = new Map()
  bot.history = []
  bot.spawns = new Map()
  bot._client.on('teams', packet => {
    if (!packet.team.startsWith('cvsv')) return
    if (packet.mode === 'add') {
      if (teams.has(packet.team)) failure = Error('Duplicate team ' + packet.team)
      teams.set(packet.team, packet)
    } else if (packet.mode === 'remove') {
      if (!teams.delete(packet.team)) failure = Error('Unknown team ' + packet.team)
    } else failure = Error('Unexpected team update')
    bot.history.push(packet)
  })
  bot._client.on('spawn_entity', packet => {
    bot.flags.delete(packet.entityId)
    bot.spawns.set(packet.entityId, [...teams.values()].flatMap(t => t.players))
  })
  bot._client.on('entity_metadata', packet => {
    for (const { key, value } of packet.metadata) {
      if (key === 0) {
        bot.flags.set(packet.entityId, Number(value))
        if (Number(value) & 64) bot.everLit.add(packet.entityId)
      }
      if (key === 2 && value) bot.names.set(packet.entityId, JSON.stringify(value))
    }
  })
}
const team = (viewer, name) => [...viewer.squadTeams.values()].find(t => t.players.includes(name))
const lit = (viewer, id) => !!(viewer.flags.get(id) & 64)
const listed = (viewer, target) => !!viewer.players[target.username]?.listed
const avatar = bot => Object.values(bot.entities).find(e => e.name === 'mannequin')
async function check (viewer, target, mate) {
  const name = target.username
  const id = target.entity.id
  await wait(() => viewer.entities[id] && team(viewer, name), `${viewer.username} sees ${name}`)
  assert.equal(team(viewer, name).nameTagVisibility, mate ? 'always' : 'never')
  assert(viewer.spawns.get(id).includes(name), 'team arrived after player spawn')
  assert.equal(lit(viewer, id), mate, 'glow ' + name)
  assert.equal(listed(viewer, target), mate, 'tab ' + name)
  assert.equal(lit(viewer, viewer.entity.id), false, 'self glow')
}

async function run () {
  await start()
  const [a, b, c, rival] = await Promise.all(['a', 'b', 'c', 'd'].map(login))
  for (const mate of [b, c]) {
    await a.ask('/party invite ' + mate.username, '已发出邀请')
    await mate.ask('/party accept', '已加入小队')
  }
  for (const bot of clients) assert.equal(bot.squadTeams.size, 0)
  await a.ask('/cv queue proving NORMAL', '已加入匹配')
  await rival.ask('/cv queue proving NORMAL', '已加入匹配')
  await Promise.all([...clients].map(bot => bot.expect('行动 #')))
  await sleep(550)
  for (const viewer of clients) for (const target of clients) {
    if (viewer !== target) await check(viewer, target, viewer !== rival && target !== rival)
  }
  assert.equal(team(a, b.username).formatting, 11)
  assert.equal(rival.everLit.size, 0)
  assert(!a.everLit.has(rival.entity.id))
  console.log('PASS team before spawn, allied names and outline, enemies never, isolated Tab')
  b.setControlState('sneak', true)
  await wait(() => (a.flags.get(b.entity.id) & 2) && (rival.flags.get(b.entity.id) & 2), 'sneak flag')
  assert.equal(a.flags.get(b.entity.id), rival.flags.get(b.entity.id) | 64)
  b.setControlState('sneak', false)
  await sleep(300)
  await check(a, b, true)
  await check(rival, b, false)
  const late = await login('e')
  await late.ask('/cv queue proving NORMAL', '已加入匹配')
  await late.expect('行动 #')
  assert.notEqual(late.profile().activeRaid, a.profile().activeRaid)
  assert.equal(late.history.length, 0)
  const oldId = b.entity.id
  b.disconnect()
  const shell = await wait(() => avatar(a) && lit(a, avatar(a).id) && avatar(a), 'disconnected teammate outline')
  assert(a.names.get(shell.id).includes(b.username))
  assert.equal(team(a, shell.uuid).nameTagVisibility, 'always')
  assert.equal(team(rival, shell.uuid).nameTagVisibility, 'never')
  assert(!rival.names.has(shell.id) && !lit(rival, shell.id))
  assert(!rival.everLit.has(shell.id))
  assert(!late.entities[shell.id] && !team(late, shell.uuid))
  assert(!team(a, b.username))
  const back = await login('b')
  await back.expect('行动 #')
  assert.notEqual(back.entity.id, oldId)
  await wait(() => !a.entities[shell.id] && !team(a, shell.uuid), 'old shell cleanup')
  await check(a, back, true)
  await check(back, a, true)
  await check(back, rival, false)
  await check(rival, back, false)
  console.log('PASS preserved flags, private disconnect avatar, new connection and separate same-map raid')
  await Promise.all([side(back, 1), side(c, -1)])
  let down = false
  for (let i = 0; i < 20 && a.profile().activeRaid; ++i) {
    const target = rival.entities[a.entity.id]
    assert(target)
    await rival.lookAt(target.position.offset(0, 1.3, 0), true)
    await sleep(110)
    rival.attack(target)
    await sleep(520)
    if (a.profile().activeRaid && a.lines.some(s => s.includes('倒地'))) {
      down = true
      await check(back, a, true)
      await check(rival, a, false)
    }
  }
  await a.expect('行动中阵亡')
  await a.expect('击杀回放')
  assert(down, 'did not observe the downed state')
  await wait(() => !a.squadTeams.size && !team(back, a.username), 'replay cleanup')
  await shift(a)
  await a.expect('正在观战队友')
  await sleep(300)
  assert.equal(a.squadTeams.size, 0)
  const duringWatch = a.history.length
  for (const target of [back, c, rival, late]) {
    assert(!a.entities[target.entity.id] && !listed(a, target))
    assert(!target.entities[a.entity.id] && !listed(target, a))
  }
  assert(!Object.values(a.entities).some(e => lit(a, e.id)))
  await check(back, c, true)
  await check(rival, c, false)
  // The client must not receive a lobby-wide list in the private spectator room.
  let arrived = false
  const enterLobby = () => { arrived = true }
  const earlyList = () => {
    if (!arrived && [back, c, rival, late].some(other => listed(a, other))) {
      failure = Error('lobby Tab restored before the return respawn')
    }
  }
  a._client.once('respawn', enterLobby)
  a._client.on('player_info', earlyList)
  await shift(a)
  await a.expect('已返回大厅')
  await wait(() => arrived && listed(a, back), 'Tab restored after spectator return')
  a._client.removeListener('player_info', earlyList)
  assert.equal(a.history.length, duringWatch)
  assert.equal(a.squadTeams.size, 0)
  await check(back, c, true)
  console.log('PASS downed teammate, replay room and spectator privacy, surviving squad unaffected')
  await Promise.all([back, c, rival, late].map(p => p.ask('/cv leave confirm', '已放弃')))
  await wait(() => [...clients].every(p => !p.squadTeams.size && [...clients].every(t => listed(p, t))), 'lobby reset')
  for (const viewer of clients) {
    assert(!Object.values(viewer.entities).some(e => lit(viewer, e.id)))
    assert(!viewer.history.some(p => p.players?.includes(late.username)))
  }
  assert.equal(late.history.length, 0)
  assert.equal(late.everLit.size, 0)
  assert.equal(rival.everLit.size, 0)
  for (const viewer of [a, b, back, c]) {
    assert(!viewer.everLit.has(rival.entity.id))
    assert(!viewer.everLit.has(viewer.entity.id))
  }
  console.log('PASS no lobby outlines or teams, all Tab profiles restored')

  // Keep the connections and entity IDs. Former allies must now be unmarked opponents.
  await back.ask('/party leave', '已离开小队')
  await rival.ask('/party invite ' + back.username, '已发出邀请')
  await back.ask('/party accept', '已加入小队')
  const next = new Map([...clients].map(p => [p, p.lines.length]))
  await a.ask('/cv queue proving NORMAL', '已加入匹配')
  await rival.ask('/cv queue proving NORMAL', '已加入匹配')
  await Promise.all([a, back, c, rival].map(p => p.expect('行动 #', next.get(p))))
  await sleep(350)
  await check(back, a, false)
  await check(a, back, false)
  await check(back, rival, true)
  await check(rival, back, true)
  await check(a, c, true)
  assert.equal(team(back, rival.username).formatting, 6)
  assert.equal(late.squadTeams.size, 0)
  assert.equal(late.history.length, 0)
  await Promise.all([a, back, c, rival].map(p => p.ask('/cv leave confirm', '已放弃')))
  await wait(() => [...clients].every(p => !p.squadTeams.size && [...clients].every(t => listed(p, t))), 'second lobby reset')
  console.log('PASS same connections in a new raid: former allies hidden, new allies gold, lobby observer unchanged')
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(b => [b.username, b.lines.slice(-4), [...b.squadTeams.values()].map(t => [t.players, t.nameTagVisibility]), [...b.flags]]), log.slice(-2400))
}).finally(async () => {
  for (const bot of clients) bot.disconnect()
  if (server?.pid && server.exitCode == null && server.signalCode == null) {
    const timeout = setTimeout(() => server.kill('SIGKILL'), 20000)
    server.stdin.write('stop\n')
    await new Promise(resolve => server.once('close', resolve))
    clearTimeout(timeout)
    if (server.exitCode !== 0 || log.includes(' ERROR ')) { process.exitCode = 1; console.error(log.slice(-1800)) }
  }
  fs.rmSync(cwd, { recursive: true, force: true })
})
