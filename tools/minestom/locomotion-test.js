// After installDist and npm ci in tools/bot. All test data lives under this worktree's build/.
const fs = require('node:fs')
const path = require('node:path')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { createRequire } = require('node:module')
const { randomBytes } = require('node:crypto')
const { setTimeout: sleep } = require('node:timers/promises')
const assert = require('node:assert/strict')
const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.resolve(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const port = 26272, host = '127.0.0.1'
const tag = 'Loc' + randomBytes(4).toString('hex')
const content = path.join(root, 'build/world-content')
const bots = []
let cwd, server, log, stopped

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(s => /^[pn]/.test(s))
}
async function wait (check, what, timeout = 10000) {
  const end = Date.now() + timeout
  while (true) {
    const result = check()
    if (result) return result
    if (Date.now() >= end || stopped) throw Error(`Timeout waiting for ${what}`)
    await sleep(35)
  }
}
async function start () {
  assert.deepEqual(listener(), [], '26272 busy')
  log = ''
  stopped = false
  server = spawn(path.join(root, 'platform/minestom/build/install/craftov/bin/craftov'), [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, JAVA_OPTS: '-Djava.awt.headless=true -Dminestom.chunk-view-distance=6',
    HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port),
    CRAFTOV_CONTENT: 'content', CRAFTOV_WAIT_SECONDS: '1', CRAFTOV_SWITCH_SECONDS: '4'
  } })
  server.once('close', () => { stopped = true })
  for (const stream of [server.stdout, server.stderr]) stream.setEncoding('utf8').on('data', chunk => { log += chunk })
  const maps = await wait(() => log.match(/^Done .*127\.0\.0\.1:26272 maps=\[(.*)\]/m), 'own server', 45000)
  assert.equal(maps[1], 'lane, other')
  assert.deepEqual(listener(), [`p${server.pid}`, `n${host}:${port}`])
}
async function stop () {
  if (!server || stopped) return
  server.stdin.end('stop\n')
  for (let i = 0; i < 200 && !stopped; i++) await sleep(100)
  if (!stopped) { server.kill('SIGKILL'); throw Error('shutdown timeout') }
  assert.equal(server.exitCode, 0)
  assert.doesNotMatch(log, /\bERROR\b|Exception|Craftov tick failed|Invalid action|Updating raid/)
  assert.deepEqual(listener(), [])
}

function prepare () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'use a linked worktree')
  cwd = fs.mkdtempSync(path.join(root, 'build/locomotion-'))
  execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import copy, shutil, sys, yaml
src = Path(sys.argv[1]); dst = Path('content')
(dst / 'maps').mkdir(parents=True)
for name in ('craftov_tpl_proving', 'craftov_lobby'):
    shutil.copytree(src / 'templates' / name, dst / 'templates' / name)
base = yaml.safe_load((src / 'maps/proving.yml').read_text())
for name in ('lane','other'):
    data = copy.deepcopy(base)
    data.update(id=name, containers=[], ai=[], bosses=[], spawns=[dict(x=13.5,y=65,z=95.5,yaw=-90,group=1)])
    (dst / 'maps' / (name + '.yml')).write_text(yaml.safe_dump(data, allow_unicode=True))
`, content], { cwd })
  const dir = path.join(cwd, 'minestom-data/players')
  fs.mkdirSync(dir, { recursive: true })
  for (const suffix of ['A', 'B', 'C']) {
    const name = tag + suffix, uuid = nameToMcOfflineUUID(name)
    const loadout = {}
    fs.writeFileSync(path.join(dir, uuid + '.json'), JSON.stringify({ name, uuid, loadout, briefed: true,
      money: 150000, receivedStarter: true, operator: 'engineer' }), { flag: 'wx' })
  }
}

async function login (suffix) {
  const username = tag + suffix
  const b = mineflayer.createBot({ host, port, username, version: '1.21.11', auth: 'offline', viewDistance: 6, logErrors: false })
  // This Mineflayer build still selects the pre-1.21 numeric sprint IDs for 1.21.11.
  const supports = b.supportFeature.bind(b)
  b.supportFeature = feature => feature === 'entityActionUsesStringMapper' || supports(feature)
  bots.push(b)
  b.lines = []
  b.on('messagestr', (text, type) => { if (type !== 'game_info') b.lines.push(text) })
  b.on('error', e => { b.failure = e })
  b.on('kicked', reason => b.lines.push(JSON.stringify(reason)))
  b.once('end', () => { b.ended = true })
  b.read = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', b._client.uuid + '.json')))
  b.ask = async (cmd, text) => {
    const from = b.lines.length
    if (cmd) b.chat('/cv ' + cmd)
    return wait(() => b.lines.slice(from).find(s => s.includes(text)), text)
  }
  b.sounds = []
  b.rides = []
  b.positions = []
  const spawns = new Map()
  b._client.on('spawn_entity', p => spawns.set(p.entityId, p))
  b._client.on('sync_entity_position', p => {
    if (b.rides.at(-1)?.id === p.entityId) b.positions.push(p)
  })
  b.gone = new Set()
  b._client.on('entity_destroy', p => p.entityIds.forEach(id => b.gone.add(id)))
  b.energyRows = []
  b._client.on('scoreboard_score', packet => {
    if (packet.scoreName !== 'craftov_status') return
    const row = JSON.stringify(packet)
    if (row.includes('体力')) b.energyRows.push(row.match(/力竭|\d+%/)?.[0])
  })
  b.stamina = []
  b._client.on('experience', p => b.stamina.push(p.experienceBar))
  b._client.on('sound_effect', p => {
    const key = JSON.stringify(p.sound).match(/craftov:(?:move|step)\.[a-z_.]+/)?.[0]
    if (key) b.sounds.push({ key, volume: p.volume, x: p.x / 8, z: p.z / 8 })
  })
  b._client.on('set_passengers', p => {
    if (p.passengers.includes(b.entity.id)) b.rides.push({ id: p.entityId, start: performance.now(), from: spawns.get(p.entityId) })
    else if (b.rides.at(-1)?.id === p.entityId) b.rides.at(-1).end = performance.now()
  })
  await wait(() => b.lines.some(s => s.includes('独立测试档案')), username)
  return b
}

async function deploy (b, map) {
  await b.ask('queue ' + map, '· ' + map + ' · 小队')
  b.key = b.read().activeRaid
  assert(b.key)
  await sleep(450)
}
async function reconnect (b) {
  b.quit()
  await wait(() => b.ended, 'logout')
  await sleep(300)
  const next = await login(b.username.at(-1))
  await wait(() => next.lines.some(s => s.includes('行动 #')), 'rejoined')
  assert.equal(next.read().activeRaid, b.key)
  next.key = b.key
  return next
}
function controls (b, shift, extra = {}) {
  b._client.write('player_input', { inputs: { forward: true, shift, sprint: b.getControlState('sprint'), ...extra } })
}
async function tap (b) {
  controls(b, true)
  await sleep(50)
  controls(b, false)
  await sleep(50)
  controls(b, true)
  await sleep(40)
  controls(b, false)
}
async function move (b, sprint, reverse = false) {
  await b.look((reverse ? 1 : -1) * Math.PI / 2, 0, true)
  b.setControlState('forward', true)
  if (sprint) b.setControlState('sprint', true)
  controls(b, b.getControlState('sneak'))
  await sleep(800)
}
async function run () {
  try {
    prepare()
    await start()
    const a = await login('A'), b = await login('B')
    let c = await login('C')
    a.chat('/party invite ' + b.username)
    await wait(() => b.lines.some(s => s.includes('邀请')), 'invite')
    b.chat('/party accept')
    await wait(() => b.lines.some(s => s.includes('已加入小队')), 'party')
    await Promise.all([deploy(a, 'lane'), deploy(c, 'other')])
    assert.equal(a.key, b.read().activeRaid)
    assert.notEqual(a.key, c.key)
    await move(a, false)
    await tap(a)
    await sleep(230)
    assert.equal(a.rides.length, 0)
    assert(b.sounds.some(s => s.key.endsWith('.walk')))
    a.clearControlStates()
    await sleep(300)
    console.log('PASS walking double tap is ignored, terrain steps', b.sounds[0])
    await move(a, true)
    assert(b.sounds.some(s => s.key.endsWith('.run')))
    const stamina = a.stamina.at(-1) ?? 1
    await tap(a)
    await wait(() => a.rides.length === 1, 'slide mount', 1600)
    const ride = a.rides[0]
    a.clearControlStates()
    await wait(() => ride.end, 'slide release', 2000)
    await sleep(200)
    // Both endpoints come from the server. The local physics loop may run ahead of mount.
    const last = a.positions.at(-1)
    const distance = Math.hypot(last.x - ride.from.x, last.z - ride.from.z)
    console.log('slide', ride.end - ride.start, distance, a.entity.position, a.stamina.slice(-6))
    assert(ride.end - ride.start > 680 && ride.end - ride.start < 1120)
    const flat = .286 * 1.4 * (1 - .93 ** 17) / .07
    assert(Math.abs(distance - flat) < .01, `${distance} vs ${flat}`)
    assert(Math.abs(a.entity.position.x - last.x) < .4)
    assert(a.entity.position.x > ride.from.x + 3.5)
    assert.equal(a.sounds.filter(s => s.key === 'craftov:move.slide').length, 1)
    assert.equal(b.sounds.filter(s => s.key === 'craftov:move.slide').length, 1)
    assert(!a.sounds.some(s => s.key.startsWith('craftov:step.')))
    assert(!c.sounds.length)
    assert(stamina - a.stamina.at(-1) >= .05 && stamina - a.stamina.at(-1) <= .10)
    assert(a.gone.has(ride.id) && b.gone.has(ride.id))
    assert(!b.entities[ride.id])
    assert(a.positions.length >= 17)
    assert(Math.abs(a.positions.at(-1).z - ride.from.z) < .05)
    console.log('PASS slide timing, direction, stamina, local and remote sound, second instance isolation')
    await move(a, true, true)
    await tap(a)
    await wait(() => a.lines.some(s => s.includes('滑铲冷却')), 'cooldown message', 800)
    assert.equal(a.rides.length, 1)
    await sleep(650)
    await tap(a)
    await wait(() => a.rides.length === 2, 'second slide')
    a.clearControlStates()
    controls(a, false, { jump: true })
    await wait(() => a.rides[1].end, 'jump dismount')
    controls(a, false, { forward: false })
    assert(a.rides[1].end - a.rides[1].start < 600)
    await sleep(300)
    assert(!b.entities[a.rides[1].id])
    console.log('PASS cooldown, renewed sprint and jump interruption')
    const prior = structuredClone(a.sounds)
    const origin = b.entity.position.clone()
    b.setControlState('sneak', true)
    await move(b, false)
    controls(b, true)
    await sleep(1600)
    b.clearControlStates()
    await sleep(300)
    assert(b.entity.position.distanceTo(origin) > 1.6)
    assert.deepEqual(a.sounds, prior)
    console.log('PASS silent walking')
    await move(c, true)
    await tap(c)
    await wait(() => c.rides.length, 'other instance slide')
    c = await reconnect(c)
    await wait(() => c.energyRows.length, 'status panel after reconnect')
    assert.match(c.energyRows[0], /^\d+%$/)
    assert(parseInt(c.energyRows[0]) < 100, `stamina reset: ${c.energyRows}`)
    assert(c.stamina.some(value => value > 0 && value < 1))
    await sleep(450)
    assert(!c.vehicle && !c.rides.length)
    assert.deepEqual(a.sounds, prior)
    console.log('PASS private seat and disconnect cleanup')
    // Keep sprinting back and forth until the live meter and the new vanilla panel agree.
    await move(c, true)
    for (let i = 0; i < 30 && !c.energyRows.includes('力竭'); i++) {
      await c.look(i % 2 ? -Math.PI / 2 : Math.PI / 2, 0, true)
      await sleep(1000)
    }
    assert(c.energyRows.includes('力竭'), c.energyRows.slice(-8))
    assert.equal(c.food, 6)
    c = await reconnect(c)
    await wait(() => c.energyRows.length && c.food === 6, 'restored sprint lock', 2000)
    assert.equal(c.energyRows[0], '力竭')
    await wait(() => c.food > 6 && /%$/.test(c.energyRows.at(-1)), 'recover after active rest', 5000)
    assert(parseInt(c.energyRows.at(-1)) >= 25)
    assert(parseInt(c.energyRows.at(-1)) < 40)
    console.log('PASS partial and exhausted reconnect, sidebar, sprint lock and normal recovery')
    await Promise.all([a, b, c].map(p => p.ask('leave confirm', '已放弃')))
    await sleep(350)
    await c.ask('range', '已进入个人靶场')
    await sleep(350)
    const rangeStamina = c.stamina.length
    await move(c, true)
    await tap(c)
    await wait(() => c.rides.length === 1, 'private range slide')
    c.clearControlStates()
    assert.equal(c.stamina.length, rangeStamina)
    await c.ask('leave', '原配装已恢复')
    await sleep(350)
    // Mineflayer keeps bot.vehicle on an empty passenger list. Check both actual packets.
    assert(c.rides[0].end && c.gone.has(c.rides[0].id))
    assert(!c.entities[c.rides[0].id])
    assert(c.stamina.slice(rangeStamina).every(xp => xp === 0))
    assert.deepEqual(a.sounds, prior)
    console.log('PASS private range has no raid stamina or leaked vehicle')
  } finally {
    for (const b of bots) if (!b.ended) b.quit()
    await stop()
    if (cwd && (!server || stopped)) fs.rmSync(cwd, { recursive: true, force: true })
  }
}
run().catch(error => {
  console.error(error, log?.slice(-1800))
  for (const b of bots) console.error(b.username, b.entity?.position, b.failure, b.lines.slice(-4), b.sounds?.slice(-6), b.rides)
  process.exitCode = 1
})
