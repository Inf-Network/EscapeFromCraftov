// Run after :platform:minestom:installDist with the exported proving map.
// Only the JVM launched below owns the fixture, accounts, console and loopback listener.
const lootWindow = require('./loot-window')
const assert = require('node:assert/strict')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { createHash, randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const dist = path.join(root, 'platform/minestom/build/install/craftov')
const host = '127.0.0.1'
const port = 26281
const modelPack = require('./model-pack')(port)
const tag = 'Rival' + randomBytes(4).toString('hex')
const bots = []
const x = 109.5, spawnZ = 84.5, crateZ = 39.5, exitZ = 45.5
let cwd, child, failure, closed, stopping
let log = ''

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

async function wait (check, what, timeout = 12000) {
  const end = Date.now() + timeout
  while (true) {
    if (failure) throw failure
    if (closed) throw Error('Own Minestom process exited')
    const result = check()
    if (result) return result
    if (Date.now() >= end) throw Error(`Timeout waiting for ${what}`)
    await sleep(25)
  }
}

async function start () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  assert.deepEqual(listener(), [], '26281 already in use')
  const jar = path.join(dist, 'lib/minestom.jar')
  console.log('Minestom app SHA-256', createHash('sha256').update(fs.readFileSync(jar)).digest('hex'))
  cwd = fs.mkdtempSync(path.join(root, 'build/npc-loot-'))
  // The east strip is flat and unobstructed. Only the copied YML changes, never the regions.
  execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import sys, yaml, shutil
repo = Path(sys.argv[1])
src = repo/'build/world-content'
x, start, point, end = map(float, sys.argv[2:])
out = Path('content')
(out / 'maps').mkdir(parents=True)
for name in ('craftov_tpl_proving', 'craftov_lobby'):
    shutil.copytree(src / 'templates' / name, out / 'templates' / name)
data = yaml.safe_load((src / 'maps/proving.yml').read_text())
assert data['template'] == 'craftov_tpl_proving'
exit_point = next(p for p in data['extracts'] if p['type'] == 'ALWAYS')
exit_point.update(x=x, y=65, z=end, seconds=2, radius=1.5, chance=1)
# One player group. Its second position is the only landing clear of the player.
data.update(id='rivals', test=False, spawns=[dict(group=1,x=x,y=65,z=z,yaw=180) for z in [start,30.5]],
            ai=[], bosses=[], extracts=[exit_point], switches=[], containers=[dict(type='vault',x=x,y=65,z=point)])
(out / 'maps/rivals.yml').write_text(yaml.safe_dump(data, allow_unicode=True))
fixture = Path('fixture/content')
fixture.mkdir(parents=True)
for file in ['items', 'loot', 'config']:
    doc = yaml.safe_load((repo/'src/main/resources'/(file+'.yml')).read_text())
    if file == 'config':
        doc['ai'].update({'operator-chance':[1,1,1], 'operator-delay-seconds':1, 'insertion-grace-ticks':2400})
    if file == 'items':
        for key,item in doc['items'].items():
            if key != 'pocket_watch' and item.get('category')=='COLLECTIBLE' and item.get('rarity')=='GOLD':
                item['lootable']=False
    if file == 'loot':
        doc['containers']['vault'].update(items=[4,4],categories={'COLLECTIBLE':1},rarity={'GOLD':1})
        doc['containers']['parcel'].update(items=[1,1],categories={'VALUABLE':1},rarity={'WHITE':1})
        doc['jackpots']={}
    (fixture/(file+'.yml')).write_text(yaml.safe_dump(doc,allow_unicode=True))
`, root, ...[x, spawnZ, crateZ, exitZ].map(String)], { cwd })
  const launcher = 'java'
  const args = ['-Djava.awt.headless=true', '-cp', path.join(cwd, 'fixture') + path.delimiter + path.join(dist, 'lib/*'),
    'net.infnetwork.snowball.craftov.minestom.Server']
  child = spawn(launcher, args, { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, JAVA_OPTS: '-Djava.awt.headless=true',
    ...modelPack.env,
    LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd, CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port),
    CRAFTOV_CONTENT: path.join(cwd, 'content'), CRAFTOV_WAIT_SECONDS: '1'
  } })
  child.once('error', error => { failure = error })
  child.once('close', () => { closed = true })
  child.stdin.on('error', error => { if (!stopping) failure = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => { log += text })
  }
  await wait(() => /^Done \(.*\)! Craftov .* 127\.0\.0\.1:26281 maps=\[rivals\]/m.test(log), 'own exported map', 45000)
  assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
}

async function login (suffix) {
  const username = tag + suffix
  require('./eligible')(cwd, username)
  const bot = mineflayer.createBot({ host, port, username, version: '1.21.11', auth: 'offline', viewDistance: 8, logErrors: false })
  const modelsReady = modelPack.attach(bot)
  bots.push(bot)
  bot.lines = []
  bot.seen = new Set()
  bot.opened = new WeakSet()
  bot.on('windowOpen', page => bot.opened.add(page))
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.on('entitySpawn', entity => { if (entity.name === 'drowned') bot.seen.add(entity.id) })
  for (const event of ['error', 'end', 'kicked']) {
    bot.on(event, value => { if (!stopping) failure ??= Error(`${username} ${event}: ${String(value)}`) })
  }
  bot.ask = (command, pattern) => {
    const start = bot.lines.length
    if (command) bot.chat('/cv ' + command)
    return wait(() => bot.lines.slice(start).find(line => pattern.test(line)), `${username} ${pattern}`)
  }
  await bot.ask('', /独立测试档案/)
  await wait(modelsReady, 'Craftov pack and inventory projection')
  assert.match(bot._client.uuid, /^[a-f0-9-]{36}$/i)
  bot.profile = () => {
    const profile = JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json'), 'utf8'))
    assert.equal(profile.name, username)
    assert.equal(profile.uuid, bot._client.uuid)
    return profile
  }
  return bot
}

const near = (pos, z, tolerance) => Math.hypot(pos.x - x, pos.y - 65, pos.z - z) < tolerance
const operators = bot => Object.values(bot.entities).filter(e => e.name === 'drowned')
const boxes = bot => Object.values(bot.entities).filter(e => e.name === 'interaction')

async function deploy (bot) {
  const line = await bot.ask('queue rivals NORMAL', /行动 #\d+ · rivals · 小队 1/)
  bot.raid = Number(line.match(/行动 #(\d+)/)[1])
  await wait(() => near(bot.entity.position, spawnZ, 0.3), 'spawn')
  await wait(() => bot.blockAt(bot.entity.position.offset(0, -1, 0))?.boundingBox === 'block', 'exported floor')
  bot.key = bot.profile().activeRaid
  assert(bot.key)
}

async function walk (bot, z) {
  const pos = bot.entity.position
  await bot.look(Math.atan2(pos.x - x, pos.z - z), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => near(bot.entity.position, z, 0.32), `${bot.username} walk to ${z}`, 18000)
  } finally {
    bot.clearControlStates()
  }
  await sleep(250)
  assert(near(bot.entity.position, z, 0.8), `Stopped at ${bot.entity.position}`)
}

async function open (bot, hit) {
  await bot.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  const page = await wait(() => bot.opened.has(bot.currentWindow) && lootWindow.revealed(bot.currentWindow), 'loot menu')
  return lootWindow.stacks(page).map(i => i.componentMap.get('item_model').data)
}

const watch = 'craftov:pocket_watch'
async function take (bot, slot) {
  const received = bot.ask('', /已放入行动背包/)
  await bot.clickWindow(slot, 0, 0)
  await received
  await sleep(200)
}

async function exercise () {
  const [a, b] = await Promise.all([login('A'), login('B')])
  await Promise.all([deploy(a), deploy(b)])
  assert.notEqual(a.key, b.key)
  assert.notEqual(a.raid, b.raid)
  await sleep(1600)
  assert.equal(a.seen.size + b.seen.size, 0, 'distant operators should be virtual')
  await walk(a, crateZ + 1)
  await wait(() => operators(a).length === 3, 'one rival squad')
  assert.equal(b.seen.size, 0)
  const leader = operators(a).find(e => JSON.stringify(e.metadata[2])?.includes('-1'))
  assert(leader, JSON.stringify(operators(a).map(e => e.metadata[2])))
  const box = boxes(a).find(e => near(e.position, crateZ, 0.2))
  assert(box && leader.position.distanceTo(box.position) <= 2.81)
  assert.deepEqual(await open(a, box), [watch])
  await take(a, 0)
  assert(!a.currentWindow)
  console.log('PASS one of four stacks left after a distant squad searched')
  await walk(a, crateZ - 0.7)
  for (let i = 0; i < 12 && a.entities[leader.id]; i++) {
    await a.lookAt(leader.position.offset(0, 1.3, 0), true)
    await sleep(120)
    a.attack(leader)
    await sleep(480)
  }
  await wait(() => !a.entities[leader.id] && a.lines.includes('已击败敌方守卫。'), 'leader defeat')
  const body = await wait(() => boxes(a).find(e => e.id !== box.id), 'leader remains')
  const loot = await open(a, body)
  assert.deepEqual(loot.slice(-3), [watch, watch, watch])
  assert.equal(loot.filter(i => i === watch).length, 3)
  a.closeWindow(a.currentWindow)
  await sleep(200)
  assert.deepEqual(await open(a, body), loot)
  for (let n = 0; n < 3; n++) await take(a, loot.length - 3)
  a.closeWindow(a.currentWindow)
  await sleep(200)
  assert.deepEqual(await open(a, body), loot.slice(0, -3))
  a.closeWindow(a.currentWindow)
  await sleep(200)
  console.log('PASS stable one-time transfer of three additional stacks into the leader bag')
  await walk(a, exitZ)
  await wait(() => a.lines.some(line => line.includes('撤离成功')), 'extraction')
  await wait(() => log.includes(`Closed raid ${a.raid}`), 'first raid closed')
  const saved = a.profile()
  const all = [...Object.values(saved.loadout), ...saved.stash, ...saved.secure, ...saved.mailbox]
  assert.equal(all.filter(i => i?.id === 'pocket_watch').length, 4)
  assert.equal(saved.stats.ai_kills, 1)
  assert.equal(saved.stats.extracts, 1)
  assert.equal(a.lines.filter(line => line.includes('已放入行动背包')).length, 4)
  assert.equal(b.profile().activeRaid, b.key)
  assert.equal(b.seen.size, 0)
  await walk(b, crateZ + 1)
  await wait(() => operators(b).length === 3, 'other squad')
  assert.equal(boxes(b).length, 1)
  assert.deepEqual(await open(b, boxes(b)[0]), [watch])
  assert(operators(b).every(e => !a.seen.has(e.id)))
  b.closeWindow(b.currentWindow)
  await b.ask('leave confirm', /已放弃本次行动/)
  await wait(() => log.includes(`Closed raid ${b.raid}`), 'second raid closed')
  assert.deepEqual(a.profile(), saved)
  assert.equal(b.profile().stats.ai_kills ?? 0, 0)
  assert.equal((log.match(/Closed raid \d+/g) || []).length, 2)
  console.log('PASS extracted exactly four watches, another instance retained its own squad and contents')
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
async function run () {
  try {
    await start()
    await exercise()
  } finally {
    stopping = true
    for (const bot of bots) bot.quit()
    if (child && !closed) {
      child.stdin.end('stop\n')
      for (let i = 0; i < 200 && !closed; i++) await sleep(100)
      if (!closed) {
        await new Promise(resolve => {
          child.once('close', resolve)
          child.kill('SIGKILL')
        })
      }
    }
    if (cwd && (!child || closed)) fs.rmSync(cwd, { recursive: true, force: true })
  }
  assert.equal(child.exitCode, 0)
  assert.doesNotMatch(log, /\bERROR\b|Exception/)
  assert.deepEqual(listener(), [])
  console.log('PASS clean shutdown and port release')
}
run().catch(error => {
  console.error(error, log.slice(-3000))
  for (const bot of bots) console.error(bot.username, bot.entity?.position, bot.lines.slice(-6), [...bot.seen])
  process.exitCode = 1
})
