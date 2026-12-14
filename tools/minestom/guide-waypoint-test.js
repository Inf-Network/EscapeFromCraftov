// Private hangar waypoints on a temporary loopback server with synthetic profiles.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { randomBytes, createHash } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const port = Number(process.env.PORT || 26394)
assert([26394, 26854].includes(port), 'Use an isolated waypoint test port')
const prefix = 'gw' + randomBytes(4).toString('hex')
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

const zip = path.join(root, 'build/minestom/pack/craftov.zip')
const sha1 = createHash('sha1').update(fs.readFileSync(zip)).digest('hex')
// This is only the pack offer. The bots inspect the local ZIP and simulate status replies.
const packURL = `http://127.0.0.1:${port}/craftov.zip`
async function start () {
  assert.deepEqual(listener(), [])
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    CRAFTOV_PACK_URL: packURL, CRAFTOV_PACK_SHA1: sha1, CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '8',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: path.join(root, 'build/world-content')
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

// Look for both variants at either station, even if an unexpected height slips through.
const waypoint = p => p.y > 67.6 && ((p.x === 9.5 && p.z === -4.4) || (p.x === 0.5 && p.z === -8.5))

async function login (suffix) {
  assert.deepEqual(listener(), [`p${server.child.pid}`, `n127.0.0.1:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  bot.lines = []
  bot.bars = new Map()
  bot.actions = []
  bot.arrows = []
  bot._client.on('boss_bar', p => {
    if (p.action === 1) bot.bars.delete(p.entityUUID)
    if (p.title) bot.bars.set(p.entityUUID, JSON.stringify(nbt.simplify(p.title)))
  })
  bot._client.on('action_bar', p => bot.actions.push(JSON.stringify(nbt.simplify(p.text))))
  bot._client.on('spawn_entity', p => {
    if (waypoint(p)) bot.arrows.push(p.x)
  })
  bot._client.on('add_resource_pack', packet => {
    bot.pack = packet
    bot.reply = result => bot._client.write('resource_pack_receive', { uuid: packet.uuid, result })
  })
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
  await bot.expect('独立测试档案')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

const arrows = bot => Object.values(bot.entities).filter(e =>
  ['item_display', 'text_display'].includes(e.name) && waypoint(e.position))
const title = bot => [...bot.bars.values()].join('')
const profile = suffix => JSON.parse(fs.readFileSync(file(suffix), 'utf8'))
function seed (suffix, tutorialMask, guideMuted = false) {
  const name = prefix + suffix
  fs.writeFileSync(file(suffix), JSON.stringify({ name, uuid: nameToMcOfflineUUID(name), money: 100000, level: 9,
    receivedStarter: true, briefed: true, tutorialMask, guideMuted, loadout: {}, stash: [] }), { flag: 'wx' })
}

async function shown (bot, x, label, packed = false) {
  const kind = packed ? 'item_display' : 'text_display'
  const arrow = await wait(() => {
    const [e] = arrows(bot)
    return e?.name === kind && e.metadata[23] && title(bot).includes(label) && e
  }, `${bot.username} ${kind} ${label}`)
  assert.equal(bot.bars.size, 1)
  assert.equal(arrows(bot).length, 1)
  assert.equal(arrow.position.x, x)
  assert.equal(arrow.position.z, x === 9.5 ? -4.4 : -8.5)
  const labelY = x === 9.5 ? 67.1 : 67.55
  assert(Math.abs(arrow.position.y - labelY - (packed ? 1 : 0.55)) < 0.001)
  assert.equal(arrow.metadata[16], 0xf000f0)
  assert.equal(arrow.metadata[9], 10)
  if (packed) {
    assert.equal(arrow.metadata[23].components.find(c => c.type === 'item_model')?.data, 'craftov:ui/waypoint')
    assert.equal(arrow.metadata[0] & 64, 64)
    assert.equal(arrow.metadata[22], 0xf2b544)
  } else assert(JSON.stringify(nbt.simplify(arrow.metadata[23])).includes('↓'))
  return arrow
}

async function cleared (bot) {
  await wait(() => !arrows(bot).length && !bot.bars.size, `${bot.username} cleared markers and direction`)
}

async function trial (bot) {
  await bot.ask('range', '已进入个人靶场')
  await cleared(bot)
  const mark = bot.dialogs.length
  bot.chat('/cv range')
  const page = await wait(() => bot.dialogs.slice(mark).find(p => p.title.text.includes('个人靶场')), 'practice menu')
  const cmd = page.actions.find(a => a.label === '试装配件').action.command
  assert(cmd.startsWith('/cv ui '))
  await bot.ask(cmd.slice(4), '已试装配件')
  await bot.ask('leave', '原配装已恢复')
}

async function walk (bot, x, z) {
  const position = bot.entity.position
  await bot.look(Math.atan2(position.x - x, position.z - z), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - x, bot.entity.position.z - z) < 0.55, `walk to ${x} ${z}`, 7500)
  } finally { bot.clearControlStates() }
  await sleep(240)
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  assert(fs.statSync(path.join(root, 'build/world-content/templates/craftov_lobby/region')).isDirectory())
  assert.equal(fs.readFileSync(zip + '.sha1', 'utf8').trim(), sha1)
  const archive = spawnSync('unzip', ['-Z1', zip], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 })
  assert.equal(archive.status, 0, archive.stderr)
  const files = new Set(archive.stdout.split('\n'))
  for (const resource of ['items/ui/waypoint.json', 'models/item/ui/waypoint.json', 'textures/item/ui/waypoint.png']) {
    assert(files.has('assets/craftov/' + resource), resource)
  }
  cwd = fs.mkdtempSync(path.join(root, 'build/guide-waypoint-'))
  fs.mkdirSync(path.dirname(file('a')), { recursive: true })
  seed('a', 0)
  seed('b', 47)
  seed('c', 59, true)
  await start()
  const [a, b, c] = await Promise.all(['a', 'b', 'c'].map(login))
  await wait(() => a.pack && b.pack && c.pack, 'pack offers')
  a.reply(1)
  c.reply(1)
  await shown(b, 0.5, '成功撤离')
  await cleared(a)
  assert.deepEqual(a.arrows, [])
  a.chat('/cv')
  await wait(() => a.dialogs.some(d => d.title.text.includes('战术终端')), 'first terminal visit')
  await a.ask('status', '大厅')
  await shown(a, 9.5, '靶场')
  assert.equal(b.pack.hash, sha1)
  for (const result of [3, 4, 0]) b.reply(result)
  const arrow = await shown(b, 0.5, '成功撤离', true)
  const offset = JSON.stringify(arrow.metadata[11])
  await wait(() => JSON.stringify(arrow.metadata[11]) !== offset, 'bobbing arrow')
  await cleared(c)
  assert.deepEqual(c.arrows, [])
  assert.deepEqual(a.arrows, [9.5])
  assert.deepEqual(b.arrows, [0.5, 0.5])
  await b.look(0, 0, true)
  await wait(() => title(b).includes('前方') && title(b).includes('27 米'), 'north at spawn')
  const mark = b.actions.length
  await b.look(Math.PI, 0, true)
  await wait(() => title(b).includes('后方'), 'turned around')
  assert.equal(b.actions.length, mark, 'direction updates wrote the action bar')
  console.log('PASS first terminal visit, private stations, muted observer, fallback, pack model, bob and yaw')

  // Go around the briefing table via the east aisle.
  await walk(b, 8.5, 8.5)
  await walk(b, 8.5, -6.5)
  await walk(b, 0.5, -6.5)
  await wait(() => title(b).includes('附近 · 右键站点'), 'arrival hint')
  assert.equal(arrows(b).length, 0, 'close arrow must not cover the bearing')
  assert.equal(b.bars.size, 1)
  const hit = Object.values(b.entities).find(e => e.name === 'interaction' && e.position.x === 0.5 && e.position.z === -8.5)
  assert(hit, 'deployment stand missing')
  await b.activateEntityAt(hit, hit.position.offset(0, 1.35, 0))
  await wait(() => b.dialogs.some(d => d.title.text.includes('部署行动')), 'deployment station dialog')
  await b.ask('status', '大厅')
  console.log('PASS walk up to the marked station, arrival cue and working deployment interaction')

  await walk(b, 7.5, -6.5)
  await shown(b, 0.5, '成功撤离', true)
  console.log('PASS arrow hidden near the station and restored after walking away')

  await a.ask('guide skip', '已跳过')
  await cleared(a)
  await shown(b, 0.5, '成功撤离', true)
  await a.ask('guide start', '已开启')
  await shown(a, 9.5, '靶场')
  await b.ask('queue proving NORMAL', '已加入匹配')
  await cleared(b)
  await b.ask('cancel', '已取消匹配')
  await shown(b, 0.5, '成功撤离', true)
  b.quit()
  await wait(() => !clients.has(b), 'logout')
  await sleep(500)
  const again = await login('b')
  await shown(again, 0.5, '成功撤离')
  await again.ask('guide skip', '已跳过')
  await cleared(again)
  console.log('PASS skip, resume, queue, cancellation and a new connection without the previous pack state')

  await a.ask('range', '已进入个人靶场')
  await cleared(a)
  await wait(() => a.actions.some(line => line.includes('FOV')), 'practice objective')
  await a.ask('leave', '原配装已恢复')
  await a.ask('status', '大厅')
  await sleep(550)
  await cleared(a)
  await a.ask('fov ok', '已确认')
  await shown(a, 9.5, '菜单试装')
  await trial(a)
  await shown(a, 0.5, '开始行动')
  assert.equal(profile('a').tutorialMask, 39)
  a.chat('/cv stash')
  await wait(() => a.currentWindow, 'inventory')
  await cleared(a)
  a.closeWindow(a.currentWindow)
  await shown(a, 0.5, '开始行动')
  console.log('PASS practice keeps its action bar, FOV has no destination, range to deployment and inventory pause')

  assert.deepEqual(c.arrows, [])
  await c.ask('guide start', '已开启')
  await shown(c, 9.5, '菜单试装')
  await trial(c)
  await wait(() => profile('c').tutorialDone, 'completed guide')
  await c.ask('status', '大厅')
  await sleep(550)
  await cleared(c)
  assert.equal(profile('c').money, 120000)
  assert.equal(profile('c').tutorialMask, 63)
  await shown(a, 0.5, '开始行动')
  console.log('PASS private cleanup on completion and one reward')
  await stop()
  console.log('PASS clean shutdown on loopback', port)
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => [bot.entity?.position, bot.lines.slice(-5), title(bot), bot.arrows, bot.failure]), server?.log.slice(-3500))
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
