// node tools/minestom/crate-cursor-test.js after installDist and tools/bot npm ci.
// Exercise the two-click selection over the real protocol in a private fixture.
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
const native = process.argv.includes('--native')
const spread = native || process.argv.includes('--spread')
const port = native ? 26568 : spread ? 26565 : 26455
const crash = process.argv.includes('--crash')
const modelPack = require('./model-pack')(port)
const host = '127.0.0.1'
const tag = 'Cursor' + randomBytes(4).toString('hex')
const clients = new Set()
const opened = new WeakSet()
const points = { crate: [104.5, 13.5], safe: [108.5, 13.5], vault: [106.5, 11.5], test_meds: [106.5, 15.5] }
const screws = 'craftov:screws', chip = 'craftov:master_chip', cpu = 'craftov:quantum_cpu'
let cwd, server, interrupted

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(tag + suffix) + '.json')
}

function fixtures () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use an independent worktree')
  fs.accessSync(path.join(lib, 'minestom.jar'), fs.constants.R_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/crate-cursor-'))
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
  for (const suffix of 'ABCD') {
    const name = tag + suffix
    const loadout = {}, secure = [], stash = []
    if (suffix === 'A' || suffix === 'D') loadout[7] = { id: 'tape', amount: 2 }
    if (spread && suffix === 'D') {
      loadout[7].amount = 5
      // Distinct, nonempty stores catch both clearing and misrouting during recovery.
      secure.push({ id: 'battery', amount: 1 })
      stash.push({ id: 'copper_coil', amount: 2 })
    }
    const luck = suffix === 'C' ? { jackpots: { master_chip: 1000 } } : {}
    const profile = { name, uuid: nameToMcOfflineUUID(name), receivedStarter: true, tutorialDone: true,
      briefed: true, level: 8, money: 150000, autoInsure: false, stash, loadout, secure, secureTier: 1, luck,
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
  assert.deepEqual(listener(), [], `${port} already in use`)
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

async function stop (hard = false) {
  server.stopping = true
  if (hard) assert(server.child.kill('SIGKILL'))
  else server.child.stdin.write('stop\n')
  await wait(() => server.closed && !clients.size, 'shutdown', 30000)
  if (hard) assert.equal(server.child.signalCode, 'SIGKILL')
  else assert.equal(server.child.exitCode, 0)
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
  bot._client.on('set_cursor_item', packet => {
    if (packet.contents?.itemCount) server.error = Error('non-empty cursor packet')
  })
  for (const event of ['window_items', 'set_slot']) bot._client.on(event, packet => {
    // The player inventory remains observable even after the crate has closed.
    if (event === 'window_items' && packet.windowId === 0 && packet.carriedItem?.itemCount) {
      server.error = Error('crate projection reached the player inventory cursor')
    }
    const page = bot.currentWindow
    if (!page || packet.windowId !== page.id) return
    page.state = packet.stateId
    if (event === 'window_items' && packet.carriedItem?.itemCount) {
      // Our listener can run before mineflayer applies the packet. Check the wire snapshot itself.
      const component = (i, key) => i?.components?.find(c => c.type === key)?.data
      const projection = component(packet.carriedItem, 'item_model')
      const selected = packet.items.find(item => component(item, 'enchantment_glint_override') &&
        component(item, 'item_model') === projection && item.itemCount >= packet.carriedItem.itemCount)
      if (!selected || !packet.windowId || ![screws, 'craftov:tape'].includes(projection)) {
        server.error = Error('unexpected cursor outside the selected stack ' + projection)
      }
    }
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

async function extract (bot, selected = false) {
  if (!selected) await close(bot)
  const mark = bot.lines.length
  const { x, z } = bot.entity.position
  await bot.look(Math.atan2(x - 106.5, z - 8.5), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - 106.5, bot.entity.position.z - 8.5) < 1.2, 'enter extraction')
  } finally { bot.clearControlStates() }
  if (selected) assert(pageOf(bot), 'still selecting when entering the exit')
  await bot.expect('撤离成功', mark)
  const saved = bot.saved()
  assert(!saved.activeRaid && !saved.deployment)
  return saved
}

const watch = 'craftov:pocket_watch'
const placed = '已放置物资'
const failed = '无法放置'
const chosen = '已选中「'
const bottom = (page, slot) => page.inventoryStart + 27 + slot
const cell = (page, slot) => page.slots[bottom(page, slot)]
const items = p => [...Object.values(p.loadout), ...p.secure, ...p.stash, ...p.mailbox]
const units = (bag, id) => bag.filter(i => i.id === id).reduce((n, i) => n + i.amount, 0)
const view = page => ({ id: page.id, state: page.state })
const total = page => top(page).reduce((n, [, size]) => n + size, 0)
function click (bot, page, slot, button = 0, mode = 0) {
  assert(Number.isInteger(page.state))
  bot._client.write('window_click', { windowId: page.id, stateId: page.state, slot, mouseButton: button,
    mode, changedSlots: [], cursorItem: null })
}

async function select (bot, index, lower = false, half = false) {
  const page = pageOf(bot)
  const state = page.state
  const mark = bot.lines.length
  const slot = lower ? bottom(page, index) : index
  click(bot, page, slot, lower && !half ? 0 : 1, lower ? 0 : 1)
  await bot.expect(chosen, mark)
  await wait(() => page.state !== state, 'selection revision')
  assert.equal(bot.currentWindow, page)
  assert.equal(page.slots[slot].componentMap.get('enchantment_glint_override')?.data, true)
  const amount = page.slots[slot].count
  const selected = half ? Math.ceil(amount / 2) : amount
  assert.equal(page.selectedItem?.count || 0, selected > 1 ? selected : 0)
  return view(page)
}

// QUICK_MOVE with button 1 must only change the private selection, even if the old
// carry cell could legally be exchanged with the clicked item or deposited in an empty cell.
async function reselect (bot, index, cancel = false) {
  const page = pageOf(bot)
  const old = view(page)
  const mark = bot.lines.length
  const contents = () => page.slots.map(i => i && [model(i), i.count])
  const before = contents()
  click(bot, old, index, 1, 1)
  await wait(() => page.state !== old.state || bot.currentWindow !== page, 'Shift+right selection')
  assert.equal(bot.currentWindow, page, 'Shift+right unexpectedly committed a placement')
  await bot.expect(cancel ? '已取消选择' : chosen, mark)
  assert.deepEqual(contents(), before)
  assert.equal(!!page.slots[index].componentMap.get('enchantment_glint_override')?.data, !cancel)
  assert(!bot.lines.slice(mark).some(line => line.includes(placed) || line.includes(failed)))
  assert(!page.selectedItem)
}

async function commit (bot, slot, expected = placed, button = 0, mode = 0) {
  const page = pageOf(bot)
  const mark = bot.lines.length
  const old = view(page)
  click(bot, old, slot, button, mode)
  click(bot, old, slot, button, mode)
  await bot.expect(expected, mark)
  await wait(() => !bot.currentWindow || pageOf(bot) && (bot.currentWindow !== page || page.state !== old.state), 'operation redraw')
  assert.equal(bot.lines.slice(mark).filter(line => line.includes(expected)).length, 1)
  return bot.currentWindow
}

// Every commit sends the same revision twice. Only the acknowledged click can spend a unit.
async function split (bot, slot, remaining) {
  const page = pageOf(bot)
  const old = view(page)
  const mark = bot.lines.length
  const next = await commit(bot, bottom(page, slot), placed, 1)
  assert.equal(next, page)
  assert.notEqual(next.state, old.state)
  await bot.expect(`还可分放 ${remaining} 件`, mark)
  assert.equal(page.selectedItem?.count || 0, remaining > 1 ? remaining : 0)
  return next
}

function drag (bot, snapshot, slots, base, release = true) {
  click(bot, snapshot, -999, base, 5)
  for (const slot of slots) click(bot, snapshot, bottom(bot.currentWindow, slot), base + 1, 5)
  if (release) click(bot, snapshot, -999, base + 2, 5)
}

async function spreadTest (a, b, c) {
  const profiles = [a.saved(), b.saved(), c.saved()]
  const donated = [[cpu, 1], [screws, 5]]
  const reward = [chip, 1]
  await select(a, 3, true)
  assert.deepEqual(top(await commit(a, 3)), donated)
  const page = await search(b, 'safe')
  assert.deepEqual(top(page), donated)
  const selected = await select(b, 1)
  // The wrong end button must invalidate both previously visited cells.
  for (const [slot, button] of [[-999, 4], [bottom(page, 6), 5], [bottom(page, 7), 5], [-999, 2], [-999, 6]]) {
    click(b, selected, slot, button, 5)
  }
  await sleep(180)
  assert.deepEqual(top(page), donated)
  assert(!cell(page, 6) && !cell(page, 7))
  assert.equal(page.state, selected.state)
  if (native) {
    const mark = b.lines.length
    drag(b, selected, [3, 4], 4)
    drag(b, selected, [5, 6], 4)
    await b.expect('还可分放 3 件', mark)
    await wait(() => page.state !== selected.state, 'drag revision')
    assert.equal(page.selectedItem.count, 3)
    assert.deepEqual([3, 4, 5, 6].map(i => cell(page, i)?.count || 0), [1, 1, 0, 0])
  } else {
    await split(b, 3, 4)
    click(b, selected, bottom(page, 5), 1)
    await split(b, 4, 3)
  }
  assert.deepEqual(top(page), [[cpu, 1], [screws, 3]])
  const stale = view(page)
  if (native) drag(b, stale, [5, 6], 0, false)
  await wait(() => pageOf(c) && top(c.currentWindow)[1]?.[1] === 3, 'other viewer sees the remainder')
  assert.deepEqual(top(c.currentWindow), [...top(page), reward])
  await select(c, 1)
  const privatePage = await commit(c, bottom(c.currentWindow, 3))
  await wait(() => pageOf(b) && b.currentWindow !== page && top(b.currentWindow).length === 1, 'competing pickup')
  if (native) click(b, stale, -999, 2, 5)
  click(b, stale, bottom(page, 5), 1)
  await sleep(180)
  assert.deepEqual([3, 4, 5].map(i => cell(b.currentWindow, i)?.count || 0), [1, 1, 0])
  assert.equal(cell(privatePage, 3).count, 3)
  assert.deepEqual(top(privatePage), [[cpu, 1], reward])
  assert.deepEqual([a.saved(), b.saved(), c.saved()], profiles)
  console.log('PASS malformed drag rejected, two units distributed, stale replay and a rival taking the rest')

  // Return all five to the same deposited origin. The private award must remain private.
  await select(c, 3, true)
  await commit(c, 3)
  for (const i of [3, 4]) {
    await wait(() => pageOf(b) && top(b.currentWindow)[1]?.[1] === i, 'handoff top-up')
    await select(b, i, true)
    await commit(b, 1)
  }
  await close(b)
  await wait(() => pageOf(a) && top(a.currentWindow)[1]?.[1] === 5, 'all five returned')
  // Auto-pickup would first fill another random partial stack from the initial roll.
  await select(a, 1)
  const returned = await commit(a, bottom(a.currentWindow, 3))
  assert.equal(cell(returned, 3).count, 5)
  await select(a, 3, true, true)
  const carry = await split(a, 6, 2)
  const old = view(carry)
  if (native) drag(a, old, [4, 5], 4, false)
  assert.equal(cell(carry, 3).count, 4)
  assert.equal(cell(carry, 6).count, 1)
  a.quit()
  await wait(() => !clients.has(a), 'disconnect between splits')
  a = await login('A')
  await a.expect('· handoff · 小队')
  const fresh = await search(a, 'safe')
  if (native) click(a, old, -999, 6, 5)
  click(a, old, bottom(fresh, 6), 1)
  await sleep(180)
  assert.equal(cell(fresh, 3).count, 4)
  assert.equal(cell(fresh, 6).count, 1)
  assert(!cell(fresh, 3).componentMap.get('enchantment_glint_override')?.data)
  await select(a, 6, true)
  const merged = await commit(a, bottom(fresh, 3))
  assert.equal(cell(merged, 3).count, 5)
  assert(!cell(merged, 6))
  await wait(() => pageOf(c) && top(c.currentWindow).length === 2, 'private offer retained')
  assert.deepEqual(top(c.currentWindow), [[cpu, 1], reward])
  assert.deepEqual([a.saved(), b.saved(), c.saved()], profiles)
  console.log('PASS return, half-stack interruption, reconnect without selection, merge and unchanged private offer')
  return a
}

async function run () {
  assert.deepEqual(listener(), [])
  const prices = fixtures()
  await start()
  let [a, b, c, d] = await Promise.all([...'ABCD'].map(login))
  const departure = d.saved()
  if (spread) {
    assert.deepEqual(departure.loadout, { 7: { id: 'tape', amount: 5 } })
    assert.deepEqual(departure.secure, [{ id: 'battery', amount: 1 }])
    assert.deepEqual(departure.stash, [{ id: 'copper_coil', amount: 2 }])
  }
  const raids = await Promise.all([a, b, c, d].map(queue))
  assert.equal(new Set(raids).size, 1)
  const initial = a.saved()
  let page = await search(a, 'crate')
  const rolled = total(page)
  assert(rolled >= 5 && top(page).every(([id]) => id === screws))
  const stale = await select(a, 0)
  assert.equal(total(page), rolled)
  await close(a)
  page = await search(a, 'crate')
  click(a, stale, bottom(page, 3))
  await sleep(180)
  assert.equal(total(page), rolled)
  assert(!cell(page, 3))
  const reserved = await select(a, 7, true)
  assert.equal(cell(page, 7).count, 2)
  page = await commit(a, 6, failed)
  assert.equal(cell(page, 7).count, 2)
  const old = await select(a, 0)
  a.quit()
  await wait(() => !clients.has(a), 'disconnect with source selected')
  a = await login('A')
  await a.expect('· handoff · 小队')
  assert.deepEqual(a.saved(), initial)
  page = await search(a, 'crate')
  click(a, old, bottom(page, 3))
  click(a, reserved, 6)
  await sleep(180)
  assert.equal(total(page), rolled)
  assert(!cell(page, 3))
  assert.equal(count(a, placed), 0)
  console.log('PASS close and reconnect retain both owners, stale windows and departure stock rejected')

  const snapshot = view(page)
  await select(a, 0)
  click(a, snapshot, bottom(page, 5))
  await sleep(120)
  assert(!cell(page, 5))
  page = await commit(a, bottom(page, 3), placed, 1)
  assert.equal(cell(page, 3).count, 1)
  assert.equal(total(page), rolled - 1)
  await commit(a, page.inventoryStart - 1, '已放入行动背包')
  assert(!a.currentWindow)
  page = await search(a, 'safe')
  assert.equal(cell(page, 3).count, 5)
  assert.deepEqual(top(page), [[cpu, 1]])
  let privatePage = await search(c, 'safe')
  assert.deepEqual(top(privatePage), [[cpu, 1], [chip, 1]])
  if (spread) {
    a = await spreadTest(a, b, c)
    page = a.currentWindow
    privatePage = c.currentWindow
  }
  const beforeSwitch = [a.saved(), c.saved()]
  const lower = await select(a, 3, true)
  await reselect(a, 0)
  click(a, lower, 0) // A late ordinary destination from the previous selection.
  await reselect(a, 0, true)
  assert.deepEqual(top(privatePage), [[cpu, 1], [chip, 1]])
  assert.equal(cell(page, 3).count, 5)
  const empty = await select(a, 3, true)
  click(a, empty, 3, 1, 1)
  await sleep(150)
  assert.equal(a.currentWindow, page)
  assert.equal(page.state, empty.state)
  assert.deepEqual(top(page), [[cpu, 1]])
  assert.equal(cell(page, 3).count, 5)
  assert.deepEqual([a.saved(), c.saved()], beforeSwitch)

  // Give the owner of the private offer a genuinely transferable unit, then return it.
  page = await commit(a, 3, placed, 1)
  await wait(() => pageOf(c) && top(c.currentWindow).length === 3, 'one public deposit beside private reward')
  privatePage = await commit(c, 1, '已放入行动背包')
  await wait(() => pageOf(a) && top(a.currentWindow).length === 1, 'deposit withdrawn')
  await select(c, 3, true)
  await reselect(c, 1)
  await reselect(c, 0)
  await reselect(c, 1)
  await reselect(c, 1, true)
  assert.deepEqual(top(privatePage), [[cpu, 1], [chip, 1]])
  assert.deepEqual(top(a.currentWindow), [[cpu, 1]])
  assert.equal(model(cell(privatePage, 3)), screws)
  assert.equal(cell(privatePage, 3).count, 1)
  assert(!cell(privatePage, 5))
  assert.deepEqual([a.saved(), c.saved()], beforeSwitch)
  await select(c, 3, true)
  privatePage = await commit(c, 2)
  await wait(() => pageOf(a) && top(a.currentWindow).length === 2, 'return to donor')
  page = await commit(a, 1, '已放入行动背包')
  await wait(() => pageOf(c) && top(c.currentWindow).length === 2, 'private offer still available')
  privatePage = c.currentWindow
  assert.equal(cell(page, 3).count, 5)
  assert(!cell(privatePage, 3))
  assert.deepEqual(top(page), [[cpu, 1]])
  assert.deepEqual(top(privatePage), [[cpu, 1], [chip, 1]])
  console.log('PASS Shift+right from transferable carry to public, blank and private cells only reselects')
  await select(c, 1)
  privatePage = await commit(c, bottom(privatePage, 5))
  assert.equal(model(cell(privatePage, 5)), chip)
  await select(c, 5, true)
  privatePage = await commit(c, 2, failed)
  assert.deepEqual(top(privatePage), [[cpu, 1]])
  await close(c)
  console.log('PASS cancel and reselect a private offer, grant once, block public return')
  await select(a, 3, true, true)
  page = await commit(a, 3)
  assert.equal(cell(page, 3).count, 2)
  assert.deepEqual(top(page), [[cpu, 1], [screws, 3]])
  await select(a, 3, true)
  page = await commit(a, 1, placed, 1)
  assert.equal(cell(page, 3).count, 1)
  assert.deepEqual(top(page), [[cpu, 1], [screws, 4]])
  await select(a, 3, true)
  page = await commit(a, 0)
  assert.equal(model(cell(page, 3)), cpu)
  assert.deepEqual(top(page), [[screws, 1], [screws, 4]])
  console.log('PASS exact one, take-all, half-stack deposit, top-up, occupied slot exchange and repeated clicks')

  const [bb, cc] = await Promise.all([b, c].map(bot => search(bot, 'safe')))
  assert.deepEqual(top(bb), top(page))
  assert.deepEqual(top(cc), top(page))
  await Promise.all([b, c].map(bot => select(bot, 1)))
  const previousPlacements = count(b, placed) + count(c, placed)
  const raced = [view(bb), view(cc)]
  for (const bot of [b, c]) click(bot, bot.currentWindow, bottom(bot.currentWindow, 3))
  await wait(() => [a, b, c].every(bot => pageOf(bot) && top(bot.currentWindow).length === 1), 'race committed')
  const [winner, other] = cell(b.currentWindow, 3) ? [b, c] : [c, b]
  assert.equal(cell(winner.currentWindow, 3).count, 4)
  assert(!cell(other.currentWindow, 3))
  for (const [i, bot] of [b, c].entries()) click(bot, raced[i], bottom(bot.currentWindow, 4))
  await sleep(180)
  assert.equal(count(b, placed) + count(c, placed) - previousPlacements, 1)
  await commit(other, 0, '已放入安全箱', 0, 1)
  await wait(() => !a.currentWindow && !winner.currentWindow, 'empty box closes all views')
  console.log('PASS competing selections award the same four units once, Shift+left secures the remainder')

  page = await search(a, 'vault')
  assert.deepEqual(top(page), [[watch, 1]])
  const beforeExit = await select(a, 3, true)
  const saved = await extract(a, true)
  assert.equal(units(items(saved), 'quantum_cpu'), 1)
  assert.equal(units(items(saved), 'pocket_watch'), 0)
  assert.equal(units(items(saved), 'screws'), rolled - 5)
  assert.equal(saved.loadout[7].amount, 2)
  click(a, beforeExit, 0)
  await sleep(120)
  assert.deepEqual(a.saved(), saved)
  const left = await search(b, 'vault')
  assert.deepEqual(top(left), [[watch, 1]])
  await commit(b, 0, '已放入快捷栏第 7 格', 6, 2)
  const results = [saved, ...await Promise.all([b, c].map(bot => extract(bot)))]
  const all = results.flatMap(items)
  assert.equal(units(all, 'screws'), rolled)
  assert.equal(units(all, 'quantum_cpu'), 1)
  assert.equal(units(all, 'pocket_watch'), 1)
  assert.equal(units(all, 'master_chip'), 1)
  assert.equal(results[2].loadout[5].id, 'master_chip')
  assert(results[2].loadout[5].uid)
  assert.equal(units(items(results[1]), 'pocket_watch'), 1)
  assert.equal(results.reduce((n, p) => n + p.tasks.find(task => task.kind === 'SEARCH').progress, 0), 3)
  assert.equal(results[2].luck.jackpots.master_chip, 0)
  assert(results.every(p => p.reports.length === 1 && !p.activeRaid && !p.deployment))
  assert.equal(results.reduce((n, p) => n + p.reports[0].profit, 0), rolled * prices.screws + prices.quantum_cpu + prices.pocket_watch + prices.master_chip)
  console.log('PASS extraction while selected, stale lobby replay, numeric take, conserved quantities and profit', rolled)

  await search(d, 'test_meds')
  const unfinished = await select(d, 7, true)
  if (native) {
    drag(d, unfinished, [3, 4], 0, false)
    await close(d)
    const fresh = await search(d, 'test_meds')
    click(d, unfinished, -999, 2, 5)
    await sleep(180)
    assert.equal(cell(fresh, 7).count, 5)
    assert(!cell(fresh, 3) && !cell(fresh, 4) && !fresh.selectedItem)
    const staged = await select(d, 7, true)
    drag(d, staged, [3, 4], 0)
    await wait(() => fresh.state !== staged.state, 'left distribution')
    assert.deepEqual([3, 4, 7].map(i => cell(fresh, i).count), [2, 2, 1])
    assert(!fresh.selectedItem)
    console.log('PASS close aborts an unfinished drag, fresh left drag spends four of five carry units')
  } else if (spread) {
    await split(d, 3, 4)
    await split(d, 4, 3)
    assert.deepEqual([3, 4, 7].map(i => cell(d.currentWindow, i).count), [1, 1, 3])
  } else assert.equal(cell(d.currentWindow, 7).count, 2)
  await stop(crash)
  await start()
  const back = await login('D')
  const restored = back.saved()
  assert(!restored.activeRaid && !restored.deployment)
  assert.deepEqual(restored.loadout, departure.loadout, 'void must restore the original carry slots')
  assert.deepEqual(restored.secure, departure.secure, 'void changed the secure case')
  assert.deepEqual(restored.stash, departure.stash, 'void changed the stash')
  assert.equal(units(items(restored), 'tape'), spread ? 5 : 2)
  assert.equal(units(items(restored), 'screws'), 0)
  assert.equal(restored.reports.length, 0)
  assert.equal(restored.mail.length, 1)
  for (const [index, suffix] of [...'ABC'].entries()) {
    const after = JSON.parse(fs.readFileSync(file(suffix), 'utf8'))
    assert.deepEqual(after.loadout, results[index].loadout)
    assert.deepEqual(after.secure, results[index].secure)
  }
  await stop()
  console.log('PASS void restores exact carry slots, secure case and stash without changing committed owners', crash ? 'crash' : 'shutdown')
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
