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
const { Vec3 } = fromBot('vec3')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const port = 26244, host = '127.0.0.1'
const tag = 'Map' + randomBytes(4).toString('hex')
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
  assert.deepEqual(listener(), [], '26244 busy')
  log = ''
  stopped = false
  server = spawn(path.join(root, 'platform/minestom/build/install/craftov/bin/craftov'), [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, JAVA_OPTS: '-Djava.awt.headless=true -Dminestom.chunk-view-distance=6',
    HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port),
    CRAFTOV_CONTENT: 'content', CRAFTOV_WAIT_SECONDS: '1', CRAFTOV_SWITCH_SECONDS: '4'
  } })
  server.once('close', () => { stopped = true })
  for (const stream of [server.stdout, server.stderr]) stream.setEncoding('utf8').on('data', chunk => { log += chunk })
  const maps = await wait(() => log.match(/^Done .*127\.0\.0\.1:26244 maps=\[(.*)\]/m), 'own server', 45000)
  assert.equal(maps[1], 'door, glass, grid, short')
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
  cwd = fs.mkdtempSync(path.join(root, 'build/mapplay-'))
  execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import copy, shutil, sys, yaml
src = Path(sys.argv[1]); dst = Path('content')
(dst / 'maps').mkdir(parents=True)
for name in ('craftov_tpl_proving', 'craftov_lobby'):
    shutil.copytree(src / 'templates' / name, dst / 'templates' / name)
base = yaml.safe_load((src / 'maps/proving.yml').read_text())
for name, x, z in [('door',8.5,51.5),('glass',45.5,35.5),('grid',99.5,35.5),('short',56.5,60.5)]:
    data = copy.deepcopy(base)
    data.update(id=name, containers=[], ai=[], bosses=[], spawns=[dict(x=x,y=65,z=z,group=1)])
    if name == 'short': data['raid-minutes'] = 1
    if name == 'door':
        point = next(e for e in data['extracts'] if e['type']=='ALWAYS')
        point.update(x=8.5, y=65, z=45.5, radius=1.7, seconds=2)
    (dst / 'maps' / (name + '.yml')).write_text(yaml.safe_dump(data, allow_unicode=True))
`, content], { cwd })
  const dir = path.join(cwd, 'minestom-data/players')
  fs.mkdirSync(dir, { recursive: true })
  for (const suffix of ['A', 'B', 'C', 'D']) {
    const name = tag + suffix, uuid = nameToMcOfflineUUID(name)
    const loadout = suffix === 'A' ? { 3: { id: 'key_dorm', amount: 1, dura: 3 } } : {}
    fs.writeFileSync(path.join(dir, uuid + '.json'), JSON.stringify({ name, uuid, loadout, briefed: true,
      money: 150000, receivedStarter: true, operator: 'engineer' }), { flag: 'wx' })
  }
}

async function login (suffix) {
  const username = tag + suffix
  const b = mineflayer.createBot({ host, port, username, version: '1.21.11', auth: 'offline', viewDistance: 6, logErrors: false })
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
  b.block = (x, y, z) => b.blockAt(new Vec3(x, y, z))
  b.click = async (x, y, z, expected) => {
    const from = b.lines.length
    const block = await wait(() => b.block(x, y, z), 'block')
    await b.activateBlock(block)
    return wait(() => b.lines.slice(from).find(s => s.includes(expected)), expected)
  }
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
async function doors (a, b) {
  await Promise.all([deploy(a, 'door'), deploy(b, 'door')])
  assert.notEqual(a.key, b.key)
  await b.click(8, 65, 48, '门被锁住')
  await a.click(8, 66, 48, '剩余 2 次')
  const opened = (bot, y) => bot.block(8, y, 48)?.getProperties().open
  await wait(() => opened(a, 65) && opened(a, 66), 'both halves')
  assert.equal(opened(b, 65), false)
  await a.click(8, 65, 48, '已关门')
  await a.click(8, 65, 48, '已开门')
  a = await reconnect(a)
  await wait(() => opened(a, 65) && opened(a, 66), 'door after reconnect')
  assert.equal(opened(b, 66), false)
  await a.look(0, 0, true)
  a.setControlState('forward', true)
  try { await wait(() => a.entity.position.z < 46, 'walk through door') } finally { a.clearControlStates() }
  await wait(() => a.lines.some(l => l.includes('撤离成功')), 'extraction')
  assert.equal(a.read().loadout['3'].dura, 2)
  await b.ask('leave confirm', '已放弃')
  console.log('PASS upper and lower door, one durable use, unlocked toggle, same-map isolation, reconnect and extraction')
  return a
}
async function glass (a, b) {
  await Promise.all([deploy(a, 'glass'), deploy(b, 'glass')])
  const pane = bot => bot.block(45, 66, 38)?.name
  await wait(() => pane(a) === 'glass_pane' && pane(b) === 'glass_pane', 'original panes')
  a.setQuickBarSlot(2)
  await a.lookAt(new Vec3(45.5, 66.5, 38.5), true)
  await sleep(250)
  a.swingArm('right')
  await wait(() => pane(a) === 'air', 'virtual pane')
  assert.equal(pane(b), 'glass_pane')
  a = await reconnect(a)
  await wait(() => pane(a) === 'air', 'pane on reconnect')
  await a.lookAt(new Vec3(45.5, 66.5, 38.5), true)
  await a.ask('skill', '部署掩体')
  await wait(() => a.block(45, 66, 37)?.name === 'tinted_glass', 'engineer cover')
  assert.equal(pane(a), 'air')
  assert.equal(pane(b), 'glass_pane')
  assert.equal(b.block(45, 66, 37).name, 'air')
  await Promise.all([a.ask('leave confirm', '已放弃'), b.ask('leave confirm', '已放弃')])
  console.log('PASS broken pane persists privately across reconnect and operator cover')
  return a
}
async function grid (a, b) {
  await Promise.all([deploy(a, 'grid'), deploy(b, 'grid')])
  await a.click(97, 66, 35, '已拉下')
  const power = bot => bot.block(97, 66, 35)?.getProperties().powered
  await wait(() => power(a), 'power on')
  assert.equal(power(b), false)
  await wait(() => power(a) === false, 'power off')
  await Promise.all([a.ask('leave confirm', '已放弃'), b.ask('leave confirm', '已放弃')])
  console.log('PASS independent lever and reset')
}
async function run () {
  try {
    prepare()
    await start()
    let a = await login('A')
    const b = await login('B')
    a = await doors(a, b)
    a = await glass(a, b)
    await grid(a, b)
    await wait(() => (log.match(/Closed raid /g) || []).length === 6, 'all instances closed')
    await deploy(a, 'short')
    await a.ask('event BLACKOUT', '没有管理局内事件的权限')
    const from = b.lines.length
    const event = await wait(() => a.lines.find(s => s.includes('【局内事件】') && !s.includes('夜间行动')), 'scheduled event', 35000)
    assert(!b.lines.slice(from).some(s => s.includes('【局内事件】')))
    await a.ask('leave confirm', '已放弃')
    await wait(() => (log.match(/Closed raid /g) || []).length === 7, 'closed with an event pending')
    console.log('PASS scheduled event isolated from lobby and cleanup:', event)
  } finally {
    for (const b of bots) if (!b.ended) b.quit()
    await stop()
    if (cwd && (!server || stopped)) fs.rmSync(cwd, { recursive: true, force: true })
  }
}
run().catch(error => {
  console.error(error, log?.slice(-1400))
  for (const b of bots) console.error(b.username, b.entity?.position, b.failure, b.lines.slice(-4))
  process.exitCode = 1
})
