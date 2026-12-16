// Mineflayer 1.21.11, installed distribution, local exported pack and terrain. No remote services.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { createHash, randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { Vec3 } = fromBot('vec3')
const host = '127.0.0.1', port = 27768, origin = 27769
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const pack = path.join(root, 'build/minestom/pack/craftov.zip')
const sha = createHash('sha1').update(fs.readFileSync(pack)).digest('hex')
const clients = new Set()
const prefix = 'pa' + randomBytes(4).toString('hex')
const fallback = 'entity.firework_rocket.large_blast'
const own = 'entity.firework_rocket.blast'
let cwd, child, closed, failure, log = ''

function listeners (number) {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${number}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(s => /^[pn]/.test(s))
}
async function wait (check, label, timeout = 14000) {
  const until = Date.now() + timeout
  for (;;) {
    if (failure) throw failure
    if (closed) throw Error('server exited')
    const value = check()
    if (value) return value
    if (Date.now() >= until) throw Error('timeout: ' + label)
    await sleep(30)
  }
}
async function start () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  for (const n of [port, origin]) assert.deepEqual(listeners(n), [])
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/peer-audio-'))
  const content = path.join(cwd, 'content')
  fs.mkdirSync(path.join(content, 'maps'), { recursive: true })
  for (const relative of ['templates', 'maps/training.yml']) {
    const source = path.join(root, 'build/world-content', relative)
    fs.accessSync(source, fs.constants.R_OK)
    fs.symlinkSync(source, path.join(content, relative))
  }
  const spawns = [[1, 13.5, 95.5], [1, 15.5, 95.5], [2, 13.5, 93], [3, 73.5, 95.5]]
    .map(([group, x, z]) => ({ group, x, z, y: 65, yaw: 180 }))
  const extracts = [{ type: 'ALWAYS', name: '常驻', x: 8.5, y: 65, z: 95.5, radius: 2, seconds: 3 }]
  fs.writeFileSync(path.join(content, 'maps/proving.yml'), JSON.stringify({ id: 'proving', spawns, extracts }), { flag: 'wx' })
  child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    JAVA_OPTS: '-Djava.awt.headless=true -Dminestom.chunk-view-distance=6', CRAFTOV_AUTH: 'local',
    CRAFTOV_PORT: String(port), CRAFTOV_PACK_FILE: pack, CRAFTOV_PACK_PORT: String(origin),
    CRAFTOV_CONTENT: content, CRAFTOV_MAX_SQUADS: '3', CRAFTOV_WAIT_SECONDS: '3', ...require('./spawn-fixture')
  } })
  child.once('close', () => { closed = true })
  child.on('error', e => { failure = e })
  child.stdin.on('error', e => { failure = e })
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', data => { log = (log + data).slice(-20000) })
  await wait(() => log.includes(`${host}:${port} maps=[proving]`), 'private server', 45000)
}
async function login (suffix, packed) {
  for (const n of [port, origin]) assert.deepEqual(listeners(n), [`p${child.pid}`, `n${host}:${n}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ host, port, username, version: '1.21.11', auth: 'offline', viewDistance: 6, logErrors: false })
  clients.add(bot)
  bot.lines = []
  bot.audio = []
  bot.cues = require('./action-cues')(bot)
  bot.on('messagestr', (text, type) => { if (type !== 'game_info') bot.lines.push(text) })
  bot.on('error', error => { if (clients.has(bot)) failure = error })
  bot.on('kicked', reason => { if (clients.has(bot)) failure = Error(JSON.stringify(reason)) })
  bot.once('end', () => { if (clients.delete(bot)) failure = Error('unexpected disconnect') })
  bot._client.once('add_resource_pack', packet => {
    if (packet.hash !== sha || packet.url !== `http://${host}:${origin}/craftov-${sha}.zip`) return (failure = Error('unexpected pack'))
    for (const result of packed ? [3, 4, 0] : [1]) bot._client.write('resource_pack_receive', { uuid: packet.uuid, result })
  })
  const names = new Map([own, fallback, 'entity.experience_orb.pickup', 'block.lever.click', 'block.note_block.chime']
    .map(name => [bot.registry.soundsByName[name].id - 1, name]))
  bot._client.on('sound_effect', p => {
    if (p.soundCategory !== 'player') return
    const key = p.sound.data?.soundName ?? names.get(p.sound.soundId)
    if (!key || (key.startsWith('craftov:') && !/^craftov:(gun|hit)\./.test(key))) return
    bot.audio.push({ key, volume: p.volume, pitch: p.pitch, x: p.x / 8, y: p.y / 8, z: p.z / 8 })
  })
  bot.ask = async (cmd, text) => {
    const mark = bot.lines.length
    bot.chat(cmd)
    return wait(() => bot.lines.slice(mark).find(line => line.includes(text)), `${username} ${text}`)
  }
  bot.raid = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json'))).activeRaid
  await wait(() => bot.lines.some(s => s.includes('独立测试档案')) && log.includes(`player=${username} status=${packed ? 'SUCCESSFULLY_LOADED' : 'DECLINED'}`), 'pack receipt')
  return bot
}
function reset () { for (const p of clients) p.audio.length = 0 }
function expect (p, ...keys) {
  assert.deepEqual(p.audio.map(sound => sound.key), keys, `${p.username}: ${JSON.stringify(p.audio)}`)
  return p.audio[0]
}
async function act (p) {
  await p.look(0, .75, true)
  await sleep(150)
  reset()
  p.swingArm('right')
  await wait(() => p.audio.length, 'first-person feedback')
  await sleep(380)
}
async function exercise () {
  const a = await login('A', true), b = await login('B', true), c = await login('C', false)
  await Promise.all([a.ask('/cv range', '已进入个人靶场'), b.ask('/cv range', '已进入个人靶场'), c.ask('/cv training', '已进入训练行动')])
  await sleep(950)
  await act(a)
  expect(a, 'craftov:gun.k47.fp')
  expect(b); expect(c)
  await Promise.all([a, b, c].map(p => p.ask('/cv leave', '原配装已恢复')))
  console.log('PASS overlapping private ranges and training isolated')

  const d = await login('D', true)
  await a.ask(`/party invite ${b.username}`, '已发出邀请')
  await b.ask('/party accept', '已加入小队')
  for (const p of [a, c, d]) await p.ask('/cv queue proving NORMAL', '已加入匹配')
  await wait(() => [a, b, c, d].every(p => p.lines.some(line => line.includes('行动 #'))), 'four participants')
  assert(a.raid() && [b, c, d].every(p => p.raid() === a.raid()))
  const e = await login('E', false)
  await e.ask('/cv queue proving NORMAL', '行动 #')
  assert(e.raid() && e.raid() !== a.raid())
  const distance = p => p.entity.position.distanceTo(a.entity.position)
  await wait(() => distance(e) < .1 && distance(d) > 32 && distance(b) === 2 && distance(c) === 2.5, 'fixture positions')
  await sleep(1000)
  const quiet = [b, c, d, e].map(p => p.cues())
  await act(a)
  expect(a, 'craftov:gun.k47.fp')
  const packed = expect(b, 'craftov:gun.k47.near')
  const plain = expect(c, fallback)
  const mid = expect(d, 'craftov:gun.k47.mid')
  assert(mid.volume > 0 && mid.volume < plain.volume)
  assert.equal(mid.x, d.entity.position.x - 4)
  expect(e)
  assert.equal(packed.x, b.entity.position.x - 4)
  assert.equal(plain.z, c.entity.position.z + 4)
  assert(packed.volume > plain.volume && plain.volume > 0)
  assert.deepEqual([b, c, d, e].map(p => p.cues()), quiet)
  console.log('PASS one owner sound, nearby packed teammate, vanilla rival, mid at 60 blocks, other raid silent', packed, plain)

  const target = await wait(() => a.entities[c.entity.id], 'visible rival')
  await a.lookAt(target.position.offset(0, 1.3, 0), true)
  await sleep(180)
  reset()
  a.attack(target)
  await wait(() => a.audio.some(s => s.key === 'craftov:hit.body'), 'confirmed private marker')
  await sleep(380)
  expect(a, 'craftov:gun.k47.fp', 'craftov:hit.body')
  assert.deepEqual(expect(b, packed.key), packed)
  assert.deepEqual(expect(c, plain.key), plain)
  assert.deepEqual(expect(d, mid.key), mid)
  expect(e)
  assert.deepEqual([b, c, d, e].map(p => p.cues()), quiet)
  console.log('PASS identical public sound for a miss and a hit, private result only on owner')

  reset()
  a.activateItem()
  await wait(() => a.audio.length, 'focus')
  a.deactivateItem()
  await sleep(350)
  a._client.write('block_dig', { status: 4, location: new Vec3(0, 0, 0), face: 1, sequence: 1 })
  await wait(() => a.audio.some(s => s.key === 'craftov:gun.reload_done'), 'completed supply action')
  expect(a, 'craftov:gun.ads', 'craftov:gun.reload_done')
  for (const p of [b, c, d, e]) expect(p)
  reset()
  a.setQuickBarSlot(3)
  await sleep(200)
  a.swingArm('right')
  await sleep(400)
  for (const p of clients) expect(p)
  console.log('PASS focus and completion private, ineligible input silent')
  await act(c)
  expect(c, own)
  expect(a, packed.key); expect(b, packed.key); expect(d, mid.key); expect(e)
  await act(e)
  expect(e, own)
  for (const p of [a, b, c, d]) expect(p)
  console.log('PASS pack choice follows the listener, same coordinates in another raid isolated both ways')
  await b.ask('/cv leave confirm', '已放弃')
  await act(c)
  expect(c, own)
  expect(a, packed.key); expect(b); expect(d, mid.key); expect(e)
  console.log('PASS settled listener no longer receives peer sounds')

  // Both nearby players hear the control event. When one leaves during the next
  // transit, the other still hears that event and the settled player stays quiet.
  await act(d)
  expect(d, 'craftov:gun.k47.fp'); expect(c, fallback); expect(a, mid.key)
  reset()
  d.swingArm('right')
  await wait(() => d.audio.length, 'source accepted before listener exit')
  expect(d, 'craftov:gun.k47.fp'); expect(c); expect(a)
  await c.ask('/cv leave confirm', '已放弃')
  await wait(() => a.audio.length, 'remaining listener after peer left')
  await sleep(300)
  expect(a, mid.key); expect(b); expect(c); expect(e)
  reset()
  d.swingArm('right')
  await wait(() => d.audio.length, 'source accepted before source exit')
  expect(d, 'craftov:gun.k47.fp'); expect(a)
  await d.ask('/cv leave confirm', '已放弃')
  await sleep(550)
  for (const bot of [a, b, c, e]) expect(bot)
  console.log('PASS departure during transit cancels only the affected listener or source')
}
async function stop () {
  for (const bot of clients) { clients.delete(bot); bot.quit() }
  if (child && !closed) {
    child.stdin.end('stop\n')
    for (let i = 0; !closed && i < 600; i++) await sleep(50)
    if (!closed) { child.kill('SIGKILL'); throw Error('shutdown timeout') }
    assert.equal(child.exitCode, 0)
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
  for (const n of [port, origin]) assert.deepEqual(listeners(n), [])
  assert(!log.includes(' ERROR '), log.slice(-1200))
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
start().then(exercise).catch(error => {
  console.error(error, [...clients].map(p => [p.username, p.entity?.position, p.audio, p.lines.slice(-2)]), log.slice(-500))
  process.exitCode = 1
}).finally(stop).catch(error => { console.error(error); process.exitCode = 1 })
