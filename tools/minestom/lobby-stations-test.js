// Headless hangar test with synthetic profiles and a private distribution on 26296.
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
const port = 26296
const prefix = 'ls' + randomBytes(4).toString('hex')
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

async function login (suffix) {
  assert.deepEqual(listener(), [`p${server.child.pid}`, `n127.0.0.1:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  bot.lines = []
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

const entities = (bot, name) => Object.values(bot.entities).filter(e => e.name === name)
const model = e => e.metadata[23]?.components?.find(c => c.type === 'item_model')?.data
const find = (bot, type, x, z) => entities(bot, type).find(e => Math.hypot(e.position.x - x, e.position.z - z) < 0.02)
const display = e => JSON.stringify(nbt.simplify(e.metadata[23]))
const ready = bot => entities(bot, 'interaction').length === 10 && entities(bot, 'text_display').length === 10 &&
  entities(bot, 'item_display').length === 9 && ['item_display', 'text_display'].every(type => entities(bot, type).every(e => e.metadata[23]))
const stations = [
  ['rank', 7.5, 16.5, '排位 · 战绩', 'golden_helmet'],
  ['collection', 13.5, 11.5, '收藏室', 'amethyst_shard'],
  ['operator', 16.5, 1.5, '干员', 'iron_helmet'],
  ['escort', 14.5, -11.5, '护航大厅', 'shield'],
  ['deploy', 0.5, -8.5, '开始行动', 'compass'],
  ['stash', -12.5, -8.5, '仓库', 'chest'],
  ['trader', -15.5, 1.5, '商人', 'emerald'],
  ['market', -12.5, 11.5, '交易行', 'gold_ingot'],
  ['range', 9.5, -4.4, '靶场', 'target']
]

function checkDisplays (bot, loaded) {
  assert.equal(entities(bot, 'interaction').length, 10)
  assert.equal(entities(bot, 'text_display').length, 10)
  assert.equal(entities(bot, 'item_display').length, loaded ? 19 : 9)
  for (const [id, x, z, label, fallback] of stations) {
    const hit = find(bot, 'interaction', x, z)
    const name = find(bot, 'text_display', x, z)
    const item = find(bot, 'item_display', x, id === 'range' ? z - 0.1 : z)
    assert(hit && name && item, id)
    assert.equal(hit.position.y, 65)
    assert(display(name).includes(label), label)
    assert.equal(name.metadata[16], 0xf000f0)
    assert.equal(item.metadata[16], 0xf000f0)
    assert.equal(item.metadata[9], 80)
    if (loaded) assert.equal(model(item), 'craftov:station/' + id)
    else {
      assert.equal(model(item), undefined)
      assert.equal(bot.registry.items[item.metadata[23].itemId].name, fallback)
    }
  }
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

const hitFor = (bot, id) => {
  const [, x, z] = id === 'board' ? ['board', 7.5, 20.5] : stations.find(s => s[0] === id)
  const hit = find(bot, 'interaction', x, z)
  assert(hit, `missing ${id}`)
  return hit
}
async function click (bot, id) {
  const hit = hitFor(bot, id)
  await bot.activateEntityAt(hit, hit.position.offset(0, 1.35, 0))
}
async function open (bot, id, title, window = false) {
  const before = bot.dialogs.length
  await click(bot, id)
  const page = await wait(() => {
    if (bot.failure) throw bot.failure
    return window ? bot.currentWindow : bot.dialogs.length > before && bot.dialogs.at(-1)
  }, `${id} -> ${title}`, 3500)
  assert(JSON.stringify(page.title).includes(title), JSON.stringify(page.title))
  if (window) bot.closeWindow(page)
  else await bot.ask('status', '大厅')
  console.log('PASS', id, title)
  return page
}

function seed (suffix, points) {
  const name = prefix + suffix
  fs.writeFileSync(file(suffix), JSON.stringify({ name, uuid: nameToMcOfflineUUID(name), money: 100000, level: 9,
    receivedStarter: true, briefed: true, tutorialDone: true, rankPoints: points, loadout: {}, stash: [] }), { flag: 'wx' })
}

async function run () {
  fs.accessSync(launcher, fs.constants.X_OK)
  assert(fs.statSync(path.join(root, 'build/world-content/templates/craftov_lobby/region')).isDirectory())
  assert.equal(fs.readFileSync(zip + '.sha1', 'utf8').trim(), sha1)
  const archive = spawnSync('unzip', ['-Z1', zip], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 })
  assert.equal(archive.status, 0, archive.stderr)
  const files = new Set(archive.stdout.split('\n'))
  for (const [id] of stations) {
    assert(files.has(`assets/craftov/items/station/${id}.json`), id)
    assert(files.has(`assets/craftov/models/item/station/${id}.json`), id)
  }
  cwd = fs.mkdtempSync(path.join(root, 'build/lobby-stations-'))
  fs.mkdirSync(path.dirname(file('a')), { recursive: true })
  seed('a', 1100)
  seed('b', 1200)
  seed('top', 3300)
  await start()
  const [a, b] = await Promise.all([login('a'), login('b')])
  await wait(() => a.pack && b.pack && [a, b].every(ready), 'pack and markers')
  for (const bot of [a, b]) {
    assert.equal(bot.pack.url, packURL)
    assert.equal(bot.pack.hash, sha1)
    checkDisplays(bot, false)
  }
  a.reply(1)
  for (const result of [3, 4, 0]) b.reply(result)
  await wait(() => entities(b, 'item_display').length === 19 && entities(b, 'item_display').every(model), 'loaded variants')
  checkDisplays(a, false)
  checkDisplays(b, true)
  await wait(() => display(find(a, 'text_display', 7.5, 20.5)).includes(prefix + 'top'), 'offline top score')
  const board = display(find(a, 'text_display', 7.5, 20.5))
  assert(board.includes('排位赛 · 赛季榜') && board.includes('3300'))
  console.log('PASS independent pack states, nine fallback items, nine pack models and offline standings')
  const spinning = find(b, 'item_display', 7.5, 16.5)
  const rotation = JSON.stringify(spinning.metadata[13])
  await wait(() => JSON.stringify(spinning.metadata[13]) !== rotation, 'interpolated rotation', 6500)
  await walk(b, 5.5, 16.5)
  const before = b.dialogs.length
  await Promise.all([click(b, 'rank'), click(b, 'rank')])
  await wait(() => b.dialogs.length > before, 'packed rank panel')
  await b.ask('status', '大厅')
  assert.equal(b.dialogs.length, before + 1)
  await b.ask('queue proving NORMAL', '已加入匹配')
  await sleep(320)
  const queued = b.lines.length
  await click(b, 'rank')
  await b.expect('请先取消匹配', queued)
  assert.equal(b.dialogs.length, before + 1)
  await b.ask('cancel', '已取消匹配')
  console.log('PASS interpolation, packed interaction, duplicate click and queue lock')
  await click(a, 'deploy')
  await a.ask('status', '大厅')
  assert.equal(a.dialogs.length, 0)
  await walk(a, 5.5, 16.5)
  const rank = await open(a, 'rank', '排位战绩')
  assert(JSON.stringify(rank.body).includes(prefix + 'top'))
  await walk(a, 7.5, 18.2)
  await open(a, 'board', '排位战绩')
  await walk(a, 11.5, 11.5)
  await open(a, 'collection', '收藏室')
  await walk(a, 14.5, 1.5)
  await open(a, 'operator', '干员')
  // The counter closes the direct path. Use the aisle west of the range stand.
  await walk(a, 8.5, 1.5)
  await walk(a, 8.5, -11.5)
  await walk(a, 12.5, -11.5)
  await open(a, 'escort', '护航大厅')
  await walk(a, 8.5, -11.5)
  await walk(a, 8.5, -6.5)
  await walk(a, 0.5, -6.5)
  await open(a, 'deploy', '部署行动')
  await walk(a, -10.5, -8.5)
  await open(a, 'stash', '仓库', true)
  await walk(a, -13.5, 1.5)
  await open(a, 'trader', '商人', true)
  await walk(a, -10.5, 11.5)
  await open(a, 'market', '交易行', true)
  await walk(a, -5.5, 8.5)
  await walk(a, 7.5, 8.5)
  await walk(a, 7.5, -4.4)
  const mark = a.lines.length
  await click(a, 'range')
  await a.expect('已进入个人靶场', mark)
  await wait(() => !find(a, 'interaction', 9.5, -4.4), 'hangar hidden in practice')
  checkDisplays(b, true)
  await a.ask('leave', '原配装已恢复')
  await wait(() => ready(a), 'lobby return')
  checkDisplays(a, false)
  console.log('PASS range transfer, private instance and lobby return')
  b.quit()
  await wait(() => !clients.has(b), 'loaded client logout')
  const fresh = await login('b')
  await wait(() => fresh.pack && ready(fresh), 'reconnect fallback')
  checkDisplays(fresh, false)
  fresh.reply(1)
  console.log('PASS same-account reconnect starts with vanilla display state')
  await stop()
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => [bot.entity?.position, bot.lines.slice(-5)]), server?.log.slice(-3500))
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
