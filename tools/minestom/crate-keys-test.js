// node tools/minestom/crate-keys-test.js after installDist and tools/bot npm ci.
// Exercise real hotbar-swap packets from three isolated clients.
const assert = require('node:assert/strict')
const { execFileSync, spawn, spawnSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const loot = require('./loot-window')
const root = path.resolve(__dirname, '../..')
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const port = 26432
const modelPack = require('./model-pack')(port)
const host = '127.0.0.1'
const tag = 'Keys' + randomBytes(4).toString('hex')
const clients = new Set()
const opened = new WeakSet()
const points = { crate: [104.5, 13.5], safe: [108.5, 13.5], vault: [106.5, 15.5] }
const screws = 'craftov:screws', chip = 'craftov:master_chip', cpu = 'craftov:quantum_cpu'
let cwd, server, interrupted

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(tag + suffix) + '.json')
}

function fixtures () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use an independent worktree')
  fs.accessSync(path.join(lib, 'minestom.jar'), fs.constants.R_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/crate-keys-'))
  // Keep the original stack sizes, prices and pity thresholds. Only this fixture narrows the pools.
  const tables = JSON.parse(execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import json, shutil, sys, yaml
root = Path(sys.argv[1])
src = root/'build/world-content'
resources = root/'src/main/resources'
out = Path('content')
(out/'maps').mkdir(parents=True)
base = yaml.safe_load((src/'maps/proving.yml').read_text())
for name in (base['template'], 'craftov_lobby'):
    shutil.copytree(src/'templates'/name, out/'templates'/name)
exit = next(e for e in base['extracts'] if e['type']=='ALWAYS')
exit.update(seconds=1, x=106.5, y=65, z=8.5)
base.update(id='handoff', test=False, ai=[], bosses=[], switches=[], extracts=[exit])
base['spawns'] = [dict(group=i, x=106.5, y=65, z=13.5) for i in range(1,5)]
base['containers'] = [dict(type=t,x=x,y=65,z=z) for t,(x,z) in json.loads(sys.argv[2]).items()]
(out/'maps/handoff.yml').write_text(yaml.safe_dump(base,allow_unicode=True))
overlay = Path('fixture/content')
overlay.mkdir(parents=True)
config, loot, items = [yaml.safe_load((resources/(name+'.yml')).read_text()) for name in ('config','loot','items')]
config['search']['seconds'].update(WHITE=0.65,RED=0.4,GOLD=0.4)
config['ai']['operator-chance'] = [0,0,0]
# Make a single accidental luck search visible in the saved raid record.
config['luck']['qualify'] = {'min-seconds':0, 'min-searches':1}
loot['jackpots'] = {'master_chip':0.0}
loot['containers']['crate'].update(items=[5,5],categories={'VALUABLE':1},rarity={'WHITE':1})
loot['containers']['vault'].update(items=[1,1],categories={'COLLECTIBLE':1},rarity={'GOLD':1})
loot['containers']['safe'].update(items=[1,1],categories={'COLLECTIBLE':1},rarity={'RED':1})
for key,item in items['items'].items():
    if (item.get('category','VALUABLE'),item.get('rarity','WHITE')) in [('VALUABLE','WHITE'),('COLLECTIBLE','RED'),('COLLECTIBLE','GOLD')]:
        if key not in ('screws','quantum_cpu','master_chip','pocket_watch'): item['lootable']=False
for key,data in [('config',config),('loot',loot),('items',items)]:
    (overlay/(key+'.yml')).write_text(yaml.safe_dump(data,allow_unicode=True,sort_keys=False))
assert items['items']['screws']['stack']==5
print(json.dumps({key:items['items'][key]['value'] for key in ('screws','quantum_cpu','master_chip','pocket_watch')}))
`, root, JSON.stringify(points)], { cwd, encoding: 'utf8' }))
  fs.mkdirSync(path.dirname(file('A')), { recursive: true })
  for (const suffix of 'ABC') {
    const name = tag + suffix
    const loadout = {}, secure = []
    if (suffix === 'A') {
      // Occupy every usable carry cell except hotbar 8. The test fills that one itself.
      for (const slot of [0, 1]) loadout[slot] = { id: 'p18', amount: 1, uid: 'slot-' + slot }
      loadout[3] = { id: 'screws', amount: 4 }
      loadout[4] = { id: 'tape', amount: 2 }
      loadout[5] = { id: 'battery', amount: 1, kit: true }
      loadout[6] = { id: 'tape', amount: 1, uid: 'personal' }
    }
    const luck = suffix === 'C' ? { jackpots: { master_chip: 1000 } } : {}
    const profile = { name, uuid: nameToMcOfflineUUID(name), receivedStarter: true, tutorialDone: true,
      briefed: true, level: 8, money: 150000, autoInsure: false, stash: [], loadout, secure, secureTier: 1, luck,
      taskDay: Math.floor((Date.now() - 14400000) / 86400000),
      tasks: ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 20, progress: 0 })) }
    fs.writeFileSync(file(suffix), JSON.stringify(profile), { flag: 'wx' })
  }
  return tables
}

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

async function wait (check, description, timeout = 15000) {
  const end = Date.now() + timeout
  while (true) {
    if (interrupted || server.error) throw interrupted || server.error
    if (!server.stopping && server.closed) throw Error('Unexpected server exit')
    const result = check()
    if (result) return result
    if (Date.now() > end) throw Error('Timeout: ' + description)
    await sleep(25)
  }
}

async function start () {
  assert(!server || server.closed)
  assert.deepEqual(listener(), [], '26302 already in use')
  const cp = path.join(cwd, 'fixture') + path.delimiter + path.join(lib, '*')
  const child = spawn('java', ['-Djava.awt.headless=true', '-Duser.timezone=UTC', '-cp', cp,
    'net.infnetwork.snowball.craftov.minestom.Server'], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8', TZ: 'UTC',
    ...modelPack.env,
    CRAFTOV_CONTENT: 'content', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2',
    CRAFTOV_MAX_SQUADS: '4', CRAFTOV_RECONNECT_SECONDS: '20'
  } })
  const run = { child, log: '', stdout: '' }
  server = run
  child.once('close', () => { run.closed = true })
  child.once('error', error => { run.error = error })
  child.stdin.on('error', error => { if (!run.stopping) run.error = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => {
      run.log += text
      if (stream === child.stdout) run.stdout += text
    })
  }
  await wait(() => run.stdout.split('\n').some(line => line.startsWith('Done (') &&
    line.includes(`${host}:${port} maps=[handoff]`)), 'own listener', 45000)
  assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
}

async function stop () {
  server.stopping = true
  server.child.stdin.write('stop\n')
  await wait(() => server.closed && !clients.size, 'shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
  assert(!server.log.includes(' ERROR '), server.log.slice(-4000))
  assert.deepEqual(listener(), [])
}

async function login (suffix) {
  assert.deepEqual(listener(), [`p${server.child.pid}`, `n${host}:${port}`])
  const username = tag + suffix
  const bot = mineflayer.createBot({ username, host, port, auth: 'offline', version: '1.21.11', viewDistance: 'tiny', logErrors: false })
  const modelsReady = modelPack.attach(bot)
  clients.add(bot)
  bot.lines = []
  for (const event of ['window_items', 'set_slot']) bot._client.on(event, packet => {
    const page = bot.currentWindow
    if (!page || packet.windowId !== page.id) return
    page.state = packet.stateId
    if (event === 'window_items') page.syncs = (page.syncs || 0) + 1
  })
  bot.on('windowOpen', page => opened.add(page))
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  bot.on('error', error => { bot.failure = error })
  bot.once('end', () => clients.delete(bot))
  bot.expect = (text, from = 0) => wait(() => {
    if (bot.failure) throw bot.failure
    assert(clients.has(bot), `Disconnected ${username}`)
    return bot.lines.slice(from).find(line => line.includes(text))
  }, `${username} ${text}`)
  bot.saved = () => JSON.parse(fs.readFileSync(file(suffix), 'utf8'))
  await bot.expect('独立测试档案')
  await wait(modelsReady, 'Craftov pack and inventory projection')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

async function queue (bot) {
  bot.chat('/cv queue handoff NORMAL')
  await bot.expect('· handoff · 小队')
  assert(bot.saved().activeRaid)
  return bot.saved().activeRaid
}

const model = item => item?.componentMap.get('item_model')?.data
const pageOf = bot => opened.has(bot.currentWindow) && bot.currentWindow
const top = page => loot.stacks(page).map(item => [model(item), item.count])
const count = (bot, text) => bot.lines.filter(line => line.includes(text)).length
async function close (bot) {
  if (bot.currentWindow) bot.closeWindow(bot.currentWindow)
  await sleep(160)
}

async function search (bot, type, early = false) {
  assert(!bot.currentWindow)
  const hit = await wait(() => Object.values(bot.entities).find(e => {
    if (e.name !== 'interaction') return false
    const [x, z] = points[type]
    return Math.hypot(e.position.x - x, e.position.y - 65, e.position.z - z) < 0.1
  }), `${type} interaction`)
  await bot.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  return wait(() => pageOf(bot) && (early ? bot.currentWindow : loot.revealed(bot.currentWindow)), type + ' revealed')
}

async function extract (bot) {
  await close(bot)
  const mark = bot.lines.length
  const { x, z } = bot.entity.position
  await bot.look(Math.atan2(x - 106.5, z - 8.5), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - 106.5, bot.entity.position.z - 8.5) < 1.2, 'enter extraction')
  } finally { bot.clearControlStates() }
  await bot.expect('撤离成功', mark)
  const saved = bot.saved()
  assert(!saved.activeRaid && !saved.deployment)
  return saved
}

const watch = 'craftov:pocket_watch'
const received = '已放入快捷栏第 '
const refused = '无法放入该快捷栏'
const cell = (page, key) => page.slots[page.inventoryStart + 27 + key]
const total = page => top(page).reduce((sum, [, n]) => sum + n, 0)
function press (bot, page, slot, key) {
  assert(Number.isInteger(page.state))
  bot._client.write('window_click', { windowId: page.id, stateId: page.state, slot, mouseButton: key,
    mode: 2, changedSlots: [], cursorItem: null })
}

async function swap (bot, slot, key, text = received, twice = false) {
  const page = pageOf(bot)
  const mark = bot.lines.length
  press(bot, page, slot, key)
  if (twice) press(bot, page, slot, key)
  await bot.expect(text, mark)
  await wait(() => !bot.currentWindow || pageOf(bot) && bot.currentWindow !== page, 'redraw')
  assert.equal(bot.lines.slice(mark).filter(line => line.includes(text)).length, 1)
  return bot.currentWindow
}

async function run () {
  const prices = fixtures()
  await start()
  const [a, b, c] = await Promise.all([...'ABC'].map(login))
  assert.equal(new Set(await Promise.all([a, b, c].map(queue))).size, 1)
  const first = await search(a, 'crate', true)
  assert(!loot.revealed(first))
  const stale = { id: first.id, state: first.state }
  press(a, first, 4, 7)
  await wait(() => loot.revealed(first), 'all rolls')
  assert.equal(top(first).length, 5)
  assert(top(first).every(([id, amount]) => id === screws && amount >= 1 && amount <= 3))
  assert.notEqual(first.state, stale.state)
  const syncs = first.syncs
  press(a, stale, 4, 7)
  await wait(() => first.syncs > syncs, 'stale reveal resync')
  for (const key of [2, 8, 40]) press(a, first, 0, key)
  press(a, first, first.inventoryStart - 1, 7)
  await sleep(200)
  assert.equal(count(a, received), 0)
  assert(a.currentWindow === first)
  assert(!cell(first, 7))
  const before = total(first)
  const index = Math.max(0, top(first).findIndex(([, n]) => n > 1))
  const partial = await swap(a, index, 3, received, true)
  assert.equal(cell(partial, 3).count, 5)
  assert.equal(total(partial), before - 1)
  press(a, first, 0, 7)
  await sleep(200)
  assert.equal(count(a, received), 1)
  console.log('PASS hidden, stale reveal, reserved keys, control, duplicate and old pages; merged one of', before)
  const moved = await swap(a, partial.inventoryStart + 27 + 4, 5, '已调整随身物资位置')
  assert.equal(model(cell(moved, 4)), 'craftov:battery')
  assert.equal(model(cell(moved, 5)), 'craftov:tape')
  assert.equal(total(moved), before - 1)
  await close(a)
  const vault = await search(a, 'vault')
  // Each refusal reopens the same data in a fresh window. Once the ID wraps,
  // an old click on key 8 would still fit and take the only watch.
  for (let i = 0; i < 127; i++) await swap(a, 0, 0, refused)
  const reused = a.currentWindow
  assert.equal(reused.id, vault.id)
  assert.notEqual(reused.state, vault.state)
  const refreshes = reused.syncs
  press(a, vault, 0, 7)
  await wait(() => reused.syncs > refreshes, 'old key rejected after ID wrap')
  assert(a.currentWindow === reused && !cell(reused, 7))
  assert.deepEqual(top(reused), [[watch, 1]])
  console.log('PASS recycled window', vault.id, 'revision', vault.state, '->', reused.state)
  for (const key of [0, 4, 5, 6]) {
    const kept = await swap(a, 0, key, refused)
    assert.deepEqual(top(kept), [[watch, 1]])
  }
  await swap(a, 0, 7)
  assert(!a.currentWindow)
  console.log('PASS own hotbar swap, reserved stock, kit and UID refused; final carry cell filled')
  const [aa, bb, cc] = await Promise.all([a, b, c].map(bot => search(bot, 'safe')))
  assert.deepEqual(top(aa), [[cpu, 1]])
  assert.deepEqual(top(bb), [[cpu, 1]])
  assert.deepEqual(top(cc), [[cpu, 1], [chip, 1]])
  assert.equal(model(cell(aa, 7)), watch)
  for (const key of [0, 1, 3, 4, 5, 6, 7]) assert(cell(aa, key), `empty key ${key + 1}`)
  const exchanged = await swap(a, 0, 7, received, true)
  const updated = await Promise.all([b, c].map(bot => wait(() => pageOf(bot) && top(bot.currentWindow)[0]?.[0] === watch && bot.currentWindow, 'shared swap')))
  assert.deepEqual(top(exchanged), [[watch, 1]])
  assert.equal(model(cell(exchanged, 7)), cpu)
  press(b, bb, 0, 3)
  await sleep(160)
  assert.equal(count(b, received), 0)
  assert.deepEqual(top(updated[1]), [[watch, 1], [chip, 1]])
  await swap(c, 1, 5)
  assert.deepEqual(top(c.currentWindow), [[watch, 1]])
  await swap(c, 0, 5, refused)
  const staleHandoff = c.currentWindow
  for (const bot of [b, c]) press(bot, bot.currentWindow, 0, 3)
  await wait(() => !a.currentWindow && !b.currentWindow && !c.currentWindow, 'single handoff')
  assert.equal(count(b, received) + count(c, received), 2)
  press(c, staleHandoff, 0, 4)
  console.log('PASS full bag exchange; other viewers refreshed; private award protected; racing transfers committed once')
  const results = await Promise.all([a, b, c].map(extract))
  const all = results.flatMap(p => [...Object.values(p.loadout), ...p.stash, ...p.mailbox, ...p.secure])
  const byId = id => all.filter(i => i.id === id)
  for (const id of ['quantum_cpu', 'pocket_watch', 'master_chip']) assert.equal(byId(id).length, 1)
  assert.equal(results[0].loadout[7].id, 'quantum_cpu')
  assert.equal(results[0].loadout[3].amount, 5)
  assert.equal(results[0].loadout[4].kit, true)
  assert.equal(results[0].loadout[6].uid, 'personal')
  assert(results[2].loadout[5].uid)
  assert.equal(results[2].luck.jackpots.master_chip, 0)
  assert.equal(results.reduce((sum, p) => sum + p.tasks[0].progress, 0), 3)
  const profit = results.reduce((sum, p) => sum + p.reports[0].profit, 0)
  assert.equal(profit, prices.screws + prices.quantum_cpu + prices.master_chip + prices.pocket_watch)
  await stop()
  assert.deepEqual([...'ABC'].map(id => JSON.parse(fs.readFileSync(file(id), 'utf8')).loadout), results.map(p => p.loadout))
  console.log('PASS three extractions, one of each rare item, one search per crate, total profit', profit)
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => [bot.username, bot.lines.slice(-8), pageOf(bot) && top(bot.currentWindow)]), server?.log.slice(-2500))
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed && server.child.pid) {
    const child = server.child
    if (child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd && (!server || server.closed)) fs.rmSync(cwd, { recursive: true, force: true })
})
