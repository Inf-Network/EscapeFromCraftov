// Run with the installed distribution, exported pack/terrain and tools/bot dependencies.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { createHash, randomBytes } = require('node:crypto')
const fs = require('node:fs')
const path = require('node:path')
const { createRequire } = require('node:module')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { Vec3 } = fromBot('vec3')
const { RaycastIterator } = fromBot('prismarine-world').iterators
const host = '127.0.0.1', port = 27735, origin = 27736
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const pack = path.join(root, 'build/minestom/pack/craftov.zip')
const digest = bytes => createHash('sha1').update(bytes).digest('hex')
const hash = digest(fs.readFileSync(pack))
const url = `http://${host}:${origin}/craftov-${hash}.zip`
const prefix = 'ptr' + randomBytes(4).toString('hex')
const clients = []
let child, cwd, closed, stopping, failure, log = ''

function listeners (number) {
  const check = spawnSync('lsof', ['-nP', '-a', `-iTCP:${number}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (check.error || check.stderr || ![0, 1].includes(check.status)) throw check.error || Error(check.stderr)
  return check.stdout.split('\n').filter(line => /^[pn]/.test(line))
}
function owned () {
  assert(child?.pid && !closed && child.exitCode == null && child.signalCode == null)
  for (const number of [port, origin]) assert.deepEqual(listeners(number), [`p${child.pid}`, `n${host}:${number}`])
  const check = spawnSync('lsof', ['-a', '-p', String(child.pid), '-d', 'cwd', '-Fn'], { encoding: 'utf8' })
  assert.equal(check.status, 0)
  assert(check.stdout.split('\n').includes('n' + fs.realpathSync(cwd)), check.stdout)
}
async function wait (check, what, timeout = 12000) {
  const end = Date.now() + timeout
  for (;;) {
    if (failure) throw failure
    if (closed) throw Error('server exited')
    const value = check()
    if (value) return value
    if (Date.now() >= end) throw Error(`timeout: ${what}`)
    await sleep(30)
  }
}
async function start () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'linked worktree required')
  for (const number of [port, origin]) assert.deepEqual(listeners(number), [], `busy: ${number}`)
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/pointer-'))
  const content = path.join(cwd, 'content')
  fs.mkdirSync(path.join(content, 'maps'), { recursive: true })
  fs.symlinkSync(path.join(root, 'build/world-content/templates'), path.join(content, 'templates'))
  // A raised interaction box lets the entire horizontal sight line stay clear of terrain.
  const at = (x, z = 95.5) => ({ x, y: 65, z })
  const map = { id: 'proving', name: '试验场', spawns: [at(13.5), at(15.5)],
    containers: [{ ...at(13.5, 92.9), y: 66, type: 'crate' }],
    extracts: [{ ...at(8.5), name: '常驻', type: 'ALWAYS', radius: 2, seconds: 2 }],
    ai: [{ ...at(26.5), kind: 'patrol', count: 4, radius: 3 }] }
  fs.writeFileSync(path.join(content, 'maps/proving.yml'), JSON.stringify(map), { flag: 'wx' })
  child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
    JAVA_OPTS: '-Djava.awt.headless=true -Dminestom.chunk-view-distance=6', CRAFTOV_CONTENT: content,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_PACK_FILE: pack, CRAFTOV_PACK_PORT: String(origin),
    CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_ENTRY_CAMERA: 'false'
  } })
  child.once('close', () => { closed = true })
  child.on('error', e => { failure = e })
  child.stdin.on('error', e => { failure = e })
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', s => { log = (log + s).slice(-12000) })
  await wait(() => log.includes(`${host}:${port} maps=[proving]`), 'owned server', 45000)
  owned()
  console.log('PASS private loopback listeners and cwd', child.pid)
}

async function join (suffix, loaded) {
  owned()
  const username = prefix + suffix
  const bot = mineflayer.createBot({ host, port, username, version: '1.21.11', auth: 'offline', viewDistance: 6, logErrors: false })
  clients.push(bot)
  bot.lines = []
  bot.cells = new Map()
  bot.shown = 0
  bot.cleared = 0
  bot.on('error', e => { if (!stopping) failure = e })
  bot.on('kicked', reason => { if (!stopping) failure = Error(JSON.stringify(reason)) })
  bot.once('end', () => { if (!stopping) failure = Error(`${username} disconnected`) })
  bot.on('messagestr', (line, kind) => { if (kind !== 'game_info') bot.lines.push(line) })
  bot.ask = async (cmd, text) => {
    const mark = bot.lines.length
    bot.chat(cmd)
    return wait(() => bot.lines.slice(mark).find(s => s.includes(text)), `${username} ${text}`)
  }
  bot._client.once('add_resource_pack', async packet => {
    try {
      assert.equal(packet.hash, hash)
      assert.equal(packet.url, url)
      const reply = result => bot._client.write('resource_pack_receive', { uuid: packet.uuid, result })
      if (loaded) {
        reply(3)
        owned()
        const response = await fetch(url, { redirect: 'error', signal: AbortSignal.timeout(12000) })
        assert.equal(response.status, 200)
        assert.equal(digest(Buffer.from(await response.arrayBuffer())), hash)
        reply(4)
        reply(0) // Mineflayer has no renderer. Simulate successful application after verifying the bytes.
      } else reply(1)
      bot.replied = true
    } catch (e) { failure = e }
  })
  const vein = bot.registry.blocksByName.sculk_vein
  bot._client.on('block_change', ({ location, type }) => {
    const cell = new Vec3(location.x, location.y, location.z)
    const key = cell.toString()
    if (type >= vein.minStateId && type <= vein.maxStateId) {
      bot.shown++
      bot.cells.set(key, cell)
      if (bot.cells.size > 1) failure = Error(`orphaned pointer: ${[...bot.cells.keys()]}`)
    } else if (bot.cells.delete(key)) {
      bot.cleared++
      if (type !== bot.registry.blocksByName.air.defaultState) failure = Error(`unexpected restoration ${key}: ${type}`)
    }
  })
  await wait(() => bot.replied && bot.lines.some(s => s.includes('独立测试档案')) && bot.inventory.slots[44] &&
    (!loaded || bot.inventory.slots[44].componentMap.get('item_model')?.data === 'craftov:ui/terminal'), 'pack negotiation')
  return bot
}

async function clear (bot, label) {
  await wait(() => !bot.cells.size, label + ' restore')
  const mark = bot.shown
  await sleep(950) // More than two normal 8-tick refresh intervals.
  if (failure) throw failure
  assert.equal(bot.shown, mark, label + ' resurfaced')
  assert.equal(bot.cells.size, 0, label)
}
async function sky (a, b) {
  const mark = a.shown
  await a.look(Math.PI, 0, true) // south, toward air
  await wait(() => a.shown >= mark + 2 && a.cells.size === 1, 'pointer refresh in air')
  const cell = [...a.cells.values()][0]
  const expected = a.entity.position.offset(0, 1.62, 3).floored()
  assert(cell.equals(expected), `${cell} != ${expected}`)
  const face = a.blockAt(cell)
  assert.equal(face.name, 'sculk_vein')
  for (const side of ['north', 'south', 'east', 'west', 'up', 'down']) assert.equal(face.getProperties()[side], true)
  assert.equal(b.blockAt(cell)?.name, 'air', 'private block visible to teammate')
  assert(a.heldItem?.componentMap.has('can_break'))
  assert(!b.heldItem?.componentMap.has('can_break'))
  return cell
}
async function yieldTo (a, b, target, height, what) {
  const old = await sky(a, b)
  const before = a.cleared
  const aim = target.position.offset(0, height, 0)
  await a.lookAt(aim, true)
  await clear(a, what)
  assert(a.cleared > before && a.blockAt(old)?.name === 'air', `${what} left the old block`)
  if (target.name === 'interaction') {
    // Mineflayer's entityAtCursor skips objects. Use the interaction dimensions received on the wire.
    const half = target.metadata[8] / 2, h = target.metadata[9]
    const { pitch, yaw, position, eyeHeight } = a.entity
    const dir = new Vec3(-Math.sin(yaw) * Math.cos(pitch), Math.sin(pitch), -Math.cos(yaw) * Math.cos(pitch))
    const eye = position.offset(0, eyeHeight, 0)
    const ray = new RaycastIterator(eye, dir, 4.5)
    assert(ray.intersect([[-half, 0, -half, half, h, half]], target.position), 'crate missed')
    assert(!a.world.raycast(eye, dir, 4.5), 'a solid block could have suppressed the pointer')
  } else assert.equal(a.entityAtCursor(4.5)?.id, target.id, `${what} not under cursor`)
  return aim
}
async function walkTo (bot, x) {
  await bot.look(-Math.PI / 2, 0, true)
  bot.setControlState('forward', true)
  try { await wait(() => bot.entity.position.x >= x - .18, `walk to ${x}`) } finally { bot.clearControlStates() }
  await sleep(300)
}
async function exercise () {
  const a = await join('A', true), b = await join('B', false)
  assert.equal(a.shown + b.shown, 0, 'pointer before deployment')
  console.log('PASS actual pack SHA-1, loaded A / declined B', hash)
  await a.ask(`/party invite ${b.username}`, '已发出邀请')
  await b.ask('/party accept', '已加入小队')
  const raid = await a.ask('/cv queue proving NORMAL trio casual nofill', '行动 #')
  await wait(() => b.lines.includes(raid), 'same raid and squad')
  await wait(() => a.entities[b.entity.id]?.uuid === b._client.uuid && a.entity.position.x === 13.5, 'teammate')
  assert.equal(a.quickBarSlot, 0)
  assert.equal(b.quickBarSlot, 0)
  await b.look(Math.PI, 0, true)
  await sky(a, b)
  a.setQuickBarSlot(1)
  await clear(a, 'non-continuous slot')
  assert(!a.heldItem?.componentMap.has('can_break'))
  a.setQuickBarSlot(0)
  const mate = a.entities[b.entity.id]
  await yieldTo(a, b, mate, 1.55, 'teammate')
  const crate = await wait(() => Object.values(a.entities).find(e => e.name === 'interaction' && e.position.distanceTo(new Vec3(13.5, 66, 92.9)) < .1), 'crate')
  const aim = await yieldTo(a, b, crate, .45, 'crate')
  await a.activateEntityAt(crate, aim)
  await wait(() => a.currentWindow?.slots[0], 'crate contents')
  await clear(a, 'open crate')
  a.closeWindow(a.currentWindow)
  await sky(a, b)
  console.log('PASS private six-face block, non-continuous slot, teammate, real crate and return to air')

  // Move only the patient out of the map spawn area. The helper waits within reach for a real rescue.
  await walkTo(b, 22.9)
  await walkTo(a, 21.05)
  await wait(() => a.lines.some(s => s.includes('倒地，靠近并右键救援')), 'downed teammate', 55000)
  const patient = a.entities[b.entity.id]
  await yieldTo(a, b, patient, .3, 'rescue')
  const duringRescue = a.shown
  await a.activateEntityAt(patient, patient.position.offset(0, .3, 0))
  await wait(() => a.lines.includes('救援成功。'), 'rescue complete')
  assert.equal(a.shown, duringRescue, 'pointer intercepted the rescue')
  console.log('PASS actual teammate rescue')
  await sky(a, b)
  const clears = a.cleared
  await a.ask('/cv leave confirm', '已放弃')
  await a.ask('/cv status', '大厅')
  const inLobby = a.shown
  await clear(a, 'after exit')
  assert(a.cleared > clears, 'missing final restoration')
  assert.equal(a.shown, inLobby, 'pointer in lobby')
  assert.equal(b.shown, 0, 'declined pack received a pointer')
  console.log('PASS exit, no-pack isolation', { shown: a.shown, cleared: a.cleared, plain: b.shown })
}
async function stop () {
  stopping = true
  for (const bot of clients) bot.quit()
  if (child && !closed) {
    child.stdin.end('stop\n')
    for (let i = 0; !closed && i < 600; i++) await sleep(50)
    if (!closed) { child.kill('SIGKILL'); throw Error('shutdown timeout') }
    assert.equal(child.exitCode, 0)
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
  for (const number of [port, origin]) assert.deepEqual(listeners(number), [], `still listening: ${number}`)
  assert(!log.includes(' ERROR '), log.slice(-1500))
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
start().then(exercise).catch(e => {
  console.error(e, clients.map(b => [b.username, b.entity?.position, b.shown, [...b.cells.keys()], b.lines.slice(-5)]), log.slice(-700))
  process.exitCode = 1
}).finally(stop).catch(e => { console.error(e); process.exitCode = 1 })
