// Viewer-specific crate displays on a temporary loopback server with synthetic profiles.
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
const port = 26438
const prefix = 'cv' + randomBytes(4).toString('hex')
const clients = new Set()
const opened = new WeakSet()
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
async function start (offer = true) {
  assert.deepEqual(listener(), [])
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    ...(offer ? { CRAFTOV_PACK_URL: packURL, CRAFTOV_PACK_SHA1: sha1 } : {}),
    ...require('./spawn-fixture'), CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: offer ? 'content' : path.join(root, 'build/world-content')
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
  bot.on('windowOpen', page => opened.add(page))
  bot.custom = []
  bot._client.on('entity_metadata', p => {
    const stack = p.metadata.find(e => e.key === 23 && e.type === 'item_stack')?.value
    const model = stack?.components?.find(c => c.type === 'item_model')?.data
    if (model?.startsWith('craftov:container/')) bot.custom.push([p.entityId, model])
  })
  bot._client.on('add_resource_pack', packet => {
    bot.pack = packet
    bot.reply = result => bot._client.write('resource_pack_receive', { uuid: packet.uuid, result })
  })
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

function prepare () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  assert.equal(fs.readFileSync(zip + '.sha1', 'utf8').trim(), sha1)
  cwd = fs.mkdtempSync(path.join(root, 'build/crate-visual-'))
  const copy = spawnSync('python3', ['-B', '-c', `
import sys, shutil, yaml, zipfile
from pathlib import Path
base = Path(sys.argv[1]); out = Path('content'); (out/'maps').mkdir(parents=True)
data = yaml.safe_load((base/'maps/proving.yml').read_text())
for template in ['craftov_lobby', data['template']]:
    shutil.copytree(base/'templates'/template, out/'templates'/template)
# Keep the actual crate definitions and positions, including the test catalog and ground drops.
data.update(spawns=[dict(group=i+1,x=98.5+i,y=65,z=80.0,yaw=180) for i in range(3)],ai=[],bosses=[])
(out/'maps/proving.yml').write_text(yaml.safe_dump(data,allow_unicode=True))
with zipfile.ZipFile(sys.argv[2]) as pack:
    for model in ['crate', 'safe', 'airdrop', 'body_bag']:
        assert 'assets/craftov/items/container/'+model+'.json' in pack.namelist()
`, path.join(root, 'build/world-content'), zip], { cwd, encoding: 'utf8' })
  assert.equal(copy.status, 0, copy.stderr)
  fs.mkdirSync(path.dirname(file('a')), { recursive: true })
  for (const suffix of ['a', 'b', 'c', 'd']) {
    const name = prefix + suffix
    const loadout = suffix === 'c' ? { 3: { id: 'screws', amount: 1 } } : {}
    fs.writeFileSync(file(suffix), JSON.stringify({ name, uuid: nameToMcOfflineUUID(name), money: 100000,
      receivedStarter: true, briefed: true, tutorialDone: true, loadout }), { flag: 'wx' })
  }
}

const samples = [[99.5, 77.5, 'crate'], [112.5, 77.5, 'safe'], [105.5, 64.5, 'airdrop'], [114.5, 64.5, 'body_bag']]
const at = (bot, name, x, y, z) => Object.values(bot.entities).filter(e => e.name === name &&
  Math.hypot(e.position.x - x, e.position.y - y, e.position.z - z) < 0.03)
const model = entity => entity?.metadata[23]?.components?.find(c => c.type === 'item_model')?.data
const itemModel = item => item?.componentMap.get('item_model')?.data

async function scene (bot, packed) {
  const ids = []
  for (const [x, z, key] of samples) {
    const expected = packed ? 'craftov:container/' + key : undefined
    const display = await wait(() => {
      const item = at(bot, 'item_display', x, 65.5, z)[0]
      return item?.metadata[23]?.itemId && model(item) === expected && item
    }, `${bot.username} ${key} packed=${packed}`)
    assert.equal(at(bot, 'item_display', x, 65.5, z).length, 1)
    assert.equal(bot.registry.items[display.metadata[23].itemId].name, 'chest')
    const hits = at(bot, 'interaction', x, 65, z)
    assert.equal(hits.length, 1)
    ids.push([hits[0].id, display.id])
  }
  return ids
}

async function search (bot, hit) {
  await bot.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  return wait(() => opened.has(bot.currentWindow) && bot.currentWindow.slots[0] && bot.currentWindow, 'shared search')
}

async function run () {
  prepare()
  await start()
  const [a, b, c] = await Promise.all(['a', 'b', 'c'].map(login))
  await wait(() => a.pack && b.pack && c.pack, 'pack offers')
  for (const p of [a, b, c]) assert.equal(p.pack.hash, sha1)
  a.reply(3)
  for (const result of [3, 4, 0]) b.reply(result)
  c.reply(1)
  await Promise.all([a, b, c].map(p => p.ask('queue proving NORMAL', '· proving · 小队')))
  const raid = () => JSON.parse(fs.readFileSync(file('b'), 'utf8')).activeRaid
  const key = raid()
  assert(key)
  const ids = await scene(a, false)
  assert.deepEqual(await scene(b, true), ids)
  assert.deepEqual(await scene(c, false), ids)
  assert.equal(a.custom.length, 0)
  assert.equal(c.custom.length, 0)
  assert(b.custom.length >= samples.length)
  console.log('PASS pending, loaded and declined viewers share one model and one hit target per station')

  const hit = ids[0][0]
  const [plain, packed] = await Promise.all([search(a, a.entities[hit]), search(b, b.entities[hit])])
  assert(itemModel(plain.slots[0]).startsWith('minecraft:'))
  assert(itemModel(packed.slots[0]).startsWith('craftov:'))
  const original = itemModel(packed.slots[0])
  const updates = b.custom.length
  b.reply(0)
  await b.ask('status', '行动')
  await sleep(200)
  assert.equal(b.custom.length, updates, 'repeated pack receipts must not resend crate models')
  console.log('PASS unchanged resource state sends no additional crate models')
  a.reply(4)
  await sleep(200)
  assert.equal(a.custom.length, 0)
  a.reply(0)
  assert.deepEqual(await scene(a, true), ids)
  await wait(() => itemModel(a.currentWindow?.slots[0]) === original, 'open menu icon change')
  assert.equal(a.currentWindow.id, plain.id)
  assert.equal(b.custom.length, updates)
  assert.deepEqual(await scene(c, false), ids)
  await a.clickWindow(0, 0, 0)
  await a.expect('已放入行动背包')
  await wait(() => [a, b].every(p => itemModel(p.currentWindow?.slots[0])?.startsWith('craftov:') &&
    itemModel(p.currentWindow.slots[0]) !== original), 'one shared withdrawal')
  assert.equal(itemModel(a.currentWindow.slots[0]), itemModel(b.currentWindow.slots[0]))
  for (const bot of [a, b]) bot.closeWindow(bot.currentWindow)
  console.log('PASS late load refreshes only that connection and preserves the open menu and shared contents')

  b.quit()
  await wait(() => !clients.has(b), 'disconnect')
  await sleep(500)
  const back = await login('b')
  await back.expect('· proving · 小队')
  assert.equal(raid(), key)
  assert.deepEqual(await scene(back, false), ids)
  assert.equal(back.custom.length, 0)
  for (const result of [3, 4, 0]) back.reply(result)
  assert.deepEqual(await scene(back, true), ids)
  assert.deepEqual(await scene(a, true), ids)
  assert.equal(c.custom.length, 0)
  console.log('PASS reconnect starts plain in the same raid and uses the new pack confirmation')

  const { x, y, z } = c.entity.position
  await c.ask('leave confirm', '已放弃本次行动')
  const body = await wait(() => at(a, 'interaction', x, y, z)[0], 'salvage target')
  const display = await wait(() => at(a, 'item_display', x, y + 0.25, z)[0], 'salvage display')
  assert.equal(model(display), undefined)
  assert.equal(a.registry.items[display.metadata[23].itemId].name, 'chest')
  await wait(() => back.entities[body.id] && back.entities[display.id], 'shared salvage')
  const loot = await search(a, body)
  assert.equal(itemModel(loot.slots[0]), 'craftov:screws')
  await a.clickWindow(0, 0, 0)
  await wait(() => [a, back].every(p => !p.entities[body.id] && !p.entities[display.id]), 'empty salvage removed for both')
  assert.deepEqual(await scene(a, true), ids)
  await Promise.all([a, back].map(p => p.ask('leave confirm', '已放弃本次行动')))
  await wait(() => [a, back, c].every(p => ids.flat().every(id => !p.entities[id])), 'raid displays gone in lobby')
  console.log('PASS salvage and raid removal retire the original model and hitbox together')
  await stop()

  // The plain-client regression was visible from the unmodified proving ground spawn.
  await start(false)
  const vanilla = await login('d')
  await vanilla.ask('queue proving NORMAL', '· proving · 小队')
  for (const [x, z] of [[8.5, 77.5], [21.5, 77.5], [6.5, 64.5], [15.5, 64.5]]) {
    const chest = await wait(() => {
      const display = at(vanilla, 'item_display', x, 65.5, z)[0]
      return display?.metadata[23]?.itemId && display
    }, 'plain chest at original spawn')
    assert.equal(at(vanilla, 'interaction', x, 65, z).length, 1)
    assert.equal(vanilla.registry.items[chest.metadata[23].itemId].name, 'chest')
    assert.equal(model(chest), undefined)
  }
  assert(!vanilla.pack && !vanilla.custom.length)
  console.log('PASS original proving spawn with no pack configured, four vanilla chest models')
  await vanilla.ask('leave confirm', '已放弃本次行动')
  await stop()
  console.log('PASS clean shutdown', port)
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => [bot.entity?.position, bot.lines.slice(-4), bot.custom.length, bot.failure]), server?.log.slice(-3500))
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
