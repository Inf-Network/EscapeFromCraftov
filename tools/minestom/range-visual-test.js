// Mineflayer 1.21.11, installed distribution, local exported pack. No remote services.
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
const host = '127.0.0.1', port = 27820, origin = 27821
const { text } = require('./model-pack')(port)
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const pack = path.join(root, 'build/minestom/pack/craftov.zip')
const sha = createHash('sha1').update(fs.readFileSync(pack)).digest('hex')
const clients = new Set()
const prefix = 'rv' + randomBytes(4).toString('hex')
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
  cwd = fs.mkdtempSync(path.join(root, 'build/range-visual-'))
  child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    JAVA_OPTS: '-Djava.awt.headless=true -Dminestom.chunk-view-distance=6', CRAFTOV_AUTH: 'local',
    CRAFTOV_PORT: String(port), CRAFTOV_PACK_FILE: pack, CRAFTOV_PACK_PORT: String(origin),
    CRAFTOV_CONTENT: 'none'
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
  bot.bars = []
  bot._client.on('action_bar', packet => bot.bars.push(text(packet.text)))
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
  const names = ['block.wood.hit', 'block.metal.hit', 'block.iron_trapdoor.close', 'block.anvil.land', 'block.piston.extend']
  const ids = new Map(names.map(key => [bot.registry.soundsByName[key].id - 1, key]))
  bot._client.on('sound_effect', p => {
    const key = p.sound.data?.soundName ?? ids.get(p.sound.soundId)
    if (key && (names.includes(key) || key.startsWith('craftov:impact.'))) bot.audio.push(key)
  })
  bot.changes = []
  bot._client.on('entity_metadata', p => {
    for (const m of p.metadata) bot.changes.push({ id: p.entityId, ...m })
  })
  bot.ask = async (cmd, text) => {
    const mark = bot.lines.length
    bot.chat(cmd)
    return wait(() => bot.lines.slice(mark).find(line => line.includes(text)), `${username} ${text}`)
  }
  await wait(() => bot.lines.some(s => s.includes('独立测试档案')) && log.includes(`player=${username} status=${packed ? 'SUCCESSFULLY_LOADED' : 'DECLINED'}`), 'pack receipt')
  return bot
}

const entities = (bot, name) => Object.values(bot.entities).filter(e => e.name === name)
const nearest = (bot, name, x) => entities(bot, name).find(e => e.position.x === x && e.position.z === -18)
const label = (bot, x) => text(nearest(bot, 'text_display', x === 14.5 ? x + 5.25 : x)?.metadata[23])
async function enter (bot, packed) {
  await bot.ask('/cv range', '已进入个人靶场')
  await wait(() => entities(bot, 'item_display').length === 9 && entities(bot, 'text_display').length === 9 &&
    entities(bot, 'block_display').length === 9 && entities(bot, 'armor_stand').length === 3 && entities(bot, 'husk').length === 6, 'nine displays and original bodies')
  await wait(() => label(bot, 14.5).includes('100/100'), 'initial label')
  for (const plate of entities(bot, 'item_display')) {
    const item = plate.metadata[23]
    if (packed) {
      const model = item.components.find(c => c.type === 'item_model')?.data
      assert.equal(model, 'craftov:fx/target_' + (plate.position.x === 4.5 ? 'bullseye' : 'silhouette'))
    } else assert.equal(item.itemId, bot.registry.itemsByName.target.id)
  }
  await sleep(850)
}
async function fullNotice (bot) {
  const objective = '命中 0 次 · 第 9 格右键打开练习菜单'
  await wait(() => bot.bars.at(-1) === objective, 'initial range objective')
  const mark = bot.bars.length
  bot._client.write('block_dig', { status: 4, location: { x: 0, y: 0, z: 0 }, face: 1, sequence: 1 })
  await wait(() => bot.bars.slice(mark).includes('已补满'), 'full notice')
  // Cross the old one-second refresh boundary during the 30-tick hold.
  await sleep(1100)
  assert.equal(bot.bars.at(-1), '已补满', 'periodic objective covered the item hint')
  await wait(() => bot.bars.at(-1) === objective, 'objective after item hint', 2500)
  assert.deepEqual(bot.bars.slice(bot.bars.indexOf('已补满', mark)), ['已补满', objective])
}
async function hit (bot, body, title, total) {
  await bot.lookAt(body.position.offset(0, 1.2, 0), true)
  await sleep(230)
  const mark = bot.bars.length
  const expected = `命中${title} · 共 ${total} 次`
  bot.swingArm('right')
  await wait(() => bot.bars.slice(mark).includes(expected), expected, 1000)
  assert.equal(bot.bars.at(-1), expected)
  assert(!bot.lines.some(line => line.includes('命中' + title)), 'range confirmation leaked into chat')
}
async function exercise () {
  const a = await login('Packed', true), b = await login('Plain', false)
  await Promise.all([enter(a, true), enter(b, false)])
  await Promise.all([fullNotice(a), fullNotice(b)])
  console.log('PASS both pack states preserve the full notice and resume the current objective')
  const moving = entities(a, 'item_display').find(e => e.position.x > 20)
  const start = moving.position.x
  await wait(() => Math.abs(moving.position.x - start) > .25, 'moving plate')
  await hit(a, nearest(a, 'armor_stand', 4.5), '固定靶', 1)
  await wait(() => label(a, 4.5).includes('命中 1 次'), 'board tally')
  assert(label(b, 4.5).includes('命中 0 次'))
  const reset = nearest(a, 'husk', 14.5), plate = nearest(a, 'item_display', 14.5)
  const mark = a.changes.length
  for (const [i, value] of ['64/100', '28/100', '3 秒复位'].entries()) {
    await hit(a, reset, '复位靶', i + 2)
    await wait(() => label(a, 14.5).includes(value), value)
  }
  await wait(() => reset.position.y < 64, 'original reset body hidden')
  assert.equal(plate.position.y, 65)
  for (const value of ['2 秒复位', '1 秒复位', '复位中', '100/100']) {
    await wait(() => label(a, 14.5).includes(value), value)
  }
  await wait(() => reset.position.y === 65, 'original reset body restored')
  const updates = a.changes.slice(mark).filter(m => m.id === plate.id)
  assert(updates.some(m => m.key === 0 && (m.value & 64)))
  assert.equal(updates.filter(m => m.key === 13).length, 6)
  assert.equal(a.cues().hit, 4)
  assert.deepEqual(a.audio, ['craftov:impact.wood', ...Array(3).fill('craftov:impact.metal'),
    'block.iron_trapdoor.close', 'block.anvil.land', 'block.piston.extend'])
  assert.deepEqual(b.audio, [])
  assert(!b.bars.some(line => line.includes(' · 共 ')), 'other session received a hit counter')
  assert(label(b, 14.5).includes('100/100'))
  console.log('PASS nine original bodies, local model and vanilla fallback, movement, four confirmed hits, six rotations and private sounds')
  await hit(b, nearest(b, 'armor_stand', 4.5), '固定靶', 1)
  await hit(b, nearest(b, 'husk', 14.5), '复位靶', 2)
  assert.deepEqual(b.audio, ['block.wood.hit', 'block.metal.hit'])
  assert.equal(b.cues().hit, 2)
  await Promise.all([a, b].map(bot => bot.ask('/cv leave', '原配装已恢复')))
  await enter(a, true)
  assert(label(a, 4.5).includes('命中 0 次'))
  await a.ask('/cv leave', '原配装已恢复')
  console.log('PASS vanilla sounds and clean re-entry')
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
