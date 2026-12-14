// node tools/minestom/shared-deposit-test.js after installDist and tools/bot npm ci.
// Use --crash to interrupt the donor's raid with a hard stop instead of graceful shutdown.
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
const crash = process.argv.includes('--crash')
const port = 26302
const modelPack = require('./model-pack')(port)
const host = '127.0.0.1'
const tag = 'Share' + randomBytes(4).toString('hex')
const clients = new Set()
const opened = new WeakSet()
const points = { crate: [104.5, 13.5], safe: [108.5, 13.5], test_meds: [106.5, 15.5] }
const deposited = '已放入共享箱', rejected = '无法放入共享箱'
const carried = '已放入行动背包', secured = '已放入安全箱'
const screws = 'craftov:screws', chip = 'craftov:master_chip', cpu = 'craftov:quantum_cpu'
let cwd, server, interrupted

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(tag + suffix) + '.json')
}

function fixtures () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use an independent worktree')
  fs.accessSync(path.join(lib, 'minestom.jar'), fs.constants.R_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/shared-deposit-'))
  // Keep the real stack sizes, values, secure rules and pity thresholds. Five rolls of 1–3
  // screws guarantee at least one full stack. Only the test server sees these item pools.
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
config['search']['seconds'].update(WHITE=0.3,RED=0.4)
config['ai']['operator-chance'] = [0,0,0]
# Make a single accidental luck search visible in the saved raid record.
config['luck']['qualify'] = {'min-seconds':0, 'min-searches':1}
loot['jackpots'] = {'master_chip':0.0}
loot['containers']['crate'].update(items=[5,5],categories={'VALUABLE':1},rarity={'WHITE':1})
loot['containers']['safe'].update(items=[1,1],categories={'COLLECTIBLE':1},rarity={'RED':1})
for key,item in items['items'].items():
    if (item.get('category','VALUABLE'),item.get('rarity','WHITE')) in [('VALUABLE','WHITE'),('COLLECTIBLE','RED')]:
        if key not in ('screws','quantum_cpu','master_chip'): item['lootable']=False
for key,data in [('config',config),('loot',loot),('items',items)]:
    (overlay/(key+'.yml')).write_text(yaml.safe_dump(data,allow_unicode=True,sort_keys=False))
assert items['items']['screws']['stack']==5
print(json.dumps({key:items['items'][key]['value'] for key in ('screws','quantum_cpu','master_chip')}))
`, root, JSON.stringify(points)], { cwd, encoding: 'utf8' }))
  fs.mkdirSync(path.dirname(file('A')), { recursive: true })
  for (const suffix of 'ABCDEFG') {
    const name = tag + suffix
    const loadout = {}, secure = []
    if (suffix === 'A' || suffix === 'E') {
      loadout[7] = { id: 'tape', amount: 5 }
      loadout[36] = { id: 'pack_1', amount: 1 }
    }
    if (suffix === 'B') {
      // Every ordinary carry cell and every secure cell is occupied. Each has room for one screw.
      loadout[3] = { id: 'screws', amount: 4 }
      for (let slot = 4; slot <= 7; slot++) loadout[slot] = { id: 'tape', amount: 5 }
      secure.push({ id: 'screws', amount: 4 }, { id: 'tape', amount: 5 }, { id: 'tape', amount: 5 })
    }
    if (suffix === 'E') secure.push({ id: 'pocket_watch', amount: 1 })
    if (suffix === 'G') loadout[3] = { id: 'battery', amount: 1, unknownBinding: { owner: name } }
    const luck = 'ABCD'.includes(suffix) ? { jackpots: { master_chip: 1000 }, pity: { RED: 7 } } : {}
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
  // Minestom sends the player inventory separately from the top-only chest packet.
  // Keep the server's last 36 cells across Mineflayer closing/replacing a chest.
  const Item = fromBot('prismarine-item')(bot.registry)
  bot.carry = Array(36).fill(null)
  bot._client.on('window_items', packet => {
    if (packet.windowId === 0) bot.carry = packet.items.slice(9, 45).map(item => Item.fromNotch(item))
  })
  bot._client.on('set_slot', packet => {
    if (packet.windowId === 0 && packet.slot >= 9 && packet.slot < 45) bot.carry[packet.slot - 9] = Item.fromNotch(packet.item)
  })
  bot._client.on('set_player_inventory', ({ slotId, contents }) => {
    if (slotId >= 0 && slotId < 36) bot.carry[(slotId + 27) % 36] = Item.fromNotch(contents)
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
const slotOf = (page, key, bot = null, amount) => {
  const items = bot ? bot.carry : page.slots.slice(0, page.inventoryStart)
  const slot = items.findIndex(item => model(item) === key && (amount == null || item.count === amount))
  assert(slot >= 0, `Missing ${key} x${amount ?? '*'} in ${bot ? 'carry' : 'crate'}: ${JSON.stringify(items.map(i => [model(i), i?.count]))}`)
  return slot + (bot ? page.inventoryStart : 0)
}

async function close (bot) {
  if (bot.currentWindow) bot.closeWindow(bot.currentWindow)
  await sleep(160)
}

async function search (bot, type) {
  assert(!bot.currentWindow)
  const hit = await wait(() => Object.values(bot.entities).find(e => {
    if (e.name !== 'interaction') return false
    const [x, z] = type === 'body' ? [106.5, 13.5] : points[type]
    return Math.hypot(e.position.x - x, e.position.y - 65, e.position.z - z) < (type === 'body' ? 1 : 0.1)
  }), `${type} interaction`)
  await bot.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  return wait(() => pageOf(bot) && loot.revealed(bot.currentWindow), type + ' revealed')
}

// No optimistic client inventory edits. A replay must carry the original window ID.
function tap (bot, page, slot, shift = false) {
  bot._client.write('window_click', { windowId: page.id, stateId: 0, slot, mouseButton: 0,
    mode: shift ? 1 : 0, changedSlots: [], cursorItem: null })
}

async function pick (bot, key, shift = false) {
  const page = pageOf(bot)
  const slot = slotOf(page, key)
  const mark = bot.lines.length
  tap(bot, page, slot, shift)
  await bot.expect(shift ? secured : carried, mark)
  await wait(() => bot.currentWindow !== page, `refresh after ${key}`)
  return { page, slot }
}

async function refuse (bot, key) {
  const before = pageOf(bot)
  const slot = slotOf(before, key, bot)
  const amount = bot.carry[slot - before.inventoryStart].count
  const stock = top(before)
  const mark = bot.lines.length
  tap(bot, before, slot, true)
  await bot.expect(rejected, mark)
  await sleep(150)
  const after = await wait(() => pageOf(bot), 'refusal redraw')
  assert.deepEqual(top(after), stock)
  slotOf(after, key, bot, amount)
  assert(!bot.lines.slice(mark).some(line => line.includes(deposited)))
}

async function give (bot, amount = 5) {
  const previous = pageOf(bot)
  const slot = slotOf(previous, screws, bot, amount)
  const mark = bot.lines.length
  tap(bot, previous, slot, true)
  tap(bot, previous, slot, true)
  await bot.expect(deposited, mark)
  const current = await wait(() => pageOf(bot) && bot.currentWindow !== previous && bot.currentWindow, 'deposit redraw')
  assert(loot.revealed(current), 'a deposit must be visible without another search')
  slotOf(current, screws, false, amount)
  tap(bot, previous, slot, true)
  await sleep(180)
  assert.equal(count(bot, deposited), 1)
  assert.equal(top(pageOf(bot)).filter(([id]) => id === screws).length, 1)
}

async function obtain (bot) {
  const source = await search(bot, 'crate')
  const items = top(source)
  assert.equal(items.length, 5)
  assert(items.every(([id, n]) => id === screws && n >= 1 && n <= 3))
  const total = items.reduce((sum, [, n]) => sum + n, 0)
  await pick(bot, 'craftov:ui/info_take_all')
  await wait(() => !bot.currentWindow, 'source rolls exhausted')
  return total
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

const units = items => items.filter(i => i.id === 'screws').reduce((sum, item) => {
  assert(item.amount > 0 && item.amount <= 5)
  return sum + item.amount
}, 0)
const inventory = p => [...Object.values(p.loadout), ...p.secure, ...p.mailbox, ...p.stash]

async function remainder (bot, n) {
  await wait(() => pageOf(bot) && top(bot.currentWindow).some(([key, qty]) => key === screws && qty === n),
    `${bot.username} sees ${n} shared units`)
  assert.deepEqual(top(bot.currentWindow), [[screws, n]], 'no private offer on player deposits')
}

async function partials (a, b, c, d) {
  await search(b, 'safe')
  await remainder(b, 5)
  const ordinary = await pick(b, screws)
  await Promise.all([a, b].map(bot => remainder(bot, 4)))
  // The old slot now points to a different quantity. Replay it in secure mode while B has room.
  tap(b, ordinary.page, ordinary.slot, true)
  await sleep(150)
  assert.equal(count(b, secured), 0)
  await search(c, 'safe')
  await remainder(c, 4)
  const before = pageOf(c)
  const staleSlot = slotOf(before, screws)
  await pick(b, screws, true)
  await Promise.all([a, b, c].map(bot => remainder(bot, 3)))
  tap(c, before, staleSlot)
  await sleep(150)
  assert.equal(count(c, carried), 0)
  await search(d, 'safe')
  await remainder(d, 3)
  console.log('PASS 5 → 4 → 3, fresh hard-pity viewers after each replacement and stale clicks rejected')

  // Both contenders have room for all three. Only one is allowed to carry them away.
  const contenders = [c, d]
  for (const bot of contenders) tap(bot, pageOf(bot), slotOf(pageOf(bot), screws))
  await wait(() => [a, b, c, d].every(bot => !bot.currentWindow), 'all four views close on depletion')
  await wait(() => contenders.some(bot => count(bot, carried)), 'one final grant')
  assert.equal(count(c, carried) + count(d, carried), 1)
  const relay = count(c, carried) ? c : d
  const final = relay === c ? d : c
  // Reopen the depleted destination without creating another natural roll or private award.
  relay.setControlState('sneak', true)
  try {
    await sleep(250)
    assert.deepEqual(top(await search(relay, 'safe')), [])
  } finally { relay.clearControlStates() }
  await give(relay, 3)
  await search(final, 'safe')
  await remainder(final, 3)
  await pick(final, screws)
  await wait(() => !relay.currentWindow && !final.currentWindow, 'relay emptied both views')
  return { relay, final }
}

async function transfer (tables) {
  const party = await Promise.all([...'ABCD'].map(login))
  const raids = await Promise.all(party.map(queue))
  assert.equal(new Set(raids).size, 1)
  const [a, b, c, d] = party
  const before = party.map(bot => bot.saved())
  const total = await obtain(a)
  await search(a, 'test_meds')
  await pick(a, 'craftov:bandage')
  await close(a)
  const first = await search(a, 'safe')
  assert.deepEqual(top(first), [[cpu, 1], [chip, 1]], 'control: real natural and guaranteed private entries')
  await pick(a, chip)
  await wait(() => pageOf(a), 'private pickup redraw')
  await refuse(a, 'craftov:tape')
  await refuse(a, 'craftov:bandage')
  await refuse(a, chip)
  await give(a)
  assert.deepEqual(top(pageOf(a)), [[cpu, 1], [screws, 5]])
  await pick(a, cpu)
  await remainder(a, 5)
  console.log('PASS starting gear, trial and private item refused; one visible stack from duplicate deposit')
  const { relay, final } = await partials(a, b, c, d)
  for (const [i, bot] of party.entries()) {
    assert.deepEqual(bot.saved().deployment, before[i].deployment)
    assert.deepEqual(bot.saved().secure, before[i].secure)
  }
  const saved = await Promise.all(party.map(extract))
  const [donor, partial] = saved
  assert.equal(units(Object.values(partial.loadout)), 5)
  assert.equal(units(partial.secure), 5)
  assert.equal(units(inventory(donor)), total - 5)
  assert.equal(units(inventory(relay.saved())), 0)
  assert.equal(units(inventory(final.saved())), 3)
  assert.equal(saved.reduce((sum, p) => sum + units(inventory(p)), 0), total + 8)
  assert.equal(saved.flatMap(inventory).filter(item => item.id === 'master_chip').length, 1)
  assert(inventory(donor).some(item => item.id === 'master_chip' && item.uid))
  assert.equal(inventory(donor).filter(item => item.id === 'quantum_cpu').length, 1)
  assert.equal(donor.loadout[7].amount, 5)
  assert.equal(donor.luck.jackpots.master_chip, 0)
  assert.equal(donor.luck.raids[0].qualified, true)
  for (const [i, p] of saved.entries()) {
    const bot = party[i]
    assert(!inventory(p).some(item => item.test || item.id === 'bandage'))
    const expected = bot === a ? tables.quantum_cpu + tables.master_chip + (total - 5) * tables.screws
      : bot === b ? 2 * tables.screws : bot === final ? 3 * tables.screws : 0
    assert.equal(p.stats.extracts, 1)
    assert.equal(p.reports.length, 1)
    assert.equal(p.reports[0].profit, expected)
    assert.equal(p.stats.extracted_value ?? 0, expected)
    assert.equal(p.luck.raids[0].net, expected)
    if (bot !== a) {
      assert.equal(p.tasks.find(t => t.kind === 'SEARCH').progress, 0)
      assert.equal(p.luck.raids[0].qualified, false)
      assert.equal(p.luck.jackpots.master_chip, 1000)
      assert.equal(p.luck.pity.RED, 7)
      assert.equal(p.luck.quota, 0)
    }
  }
  console.log('PASS sole final owner after contested pickup and second handoff, exact profits, no extra luck or search tasks',
    { total, relay: relay.username, owner: final.username, profit: saved.map(p => p.reports[0].profit) })
  for (const bot of party) bot.quit()
  await wait(() => !clients.size, 'first group logout')
}

async function recovery (tables) {
  const [e, f, g] = await Promise.all([...'EFG'].map(login))
  e.chat('/party invite ' + f.username)
  await e.expect('已发出邀请')
  f.chat('/party accept')
  await f.expect('已加入小队')
  const initial = e.saved()
  await Promise.all([queue(e), f.expect('· handoff · 小队'), queue(g)])
  assert.equal(e.saved().activeRaid, f.saved().activeRaid)
  assert.equal(e.saved().activeRaid, g.saved().activeRaid)
  await obtain(e)
  g.chat('/cv leave confirm')
  await g.expect('已放弃本次行动')
  const body = await search(e, 'body')
  assert.deepEqual(top(body), [['craftov:battery', 1]])
  const slot = slotOf(body, screws, e, 5)
  tap(e, body, slot, true)
  await sleep(250)
  assert.equal(count(e, deposited), 0)
  assert.deepEqual(top(pageOf(e)), [['craftov:battery', 1]])
  slotOf(pageOf(e), screws, e, 5)
  await pick(e, 'craftov:battery')
  await wait(() => !e.currentWindow, 'remains removed')
  await search(e, 'safe')
  // This extension-bearing record came from another player, not E's deployment snapshot.
  await refuse(e, 'craftov:battery')
  await give(e)
  await search(f, 'safe')
  await pick(f, screws)
  const out = await extract(f)
  assert.equal(units(inventory(out)), 5)
  assert.equal(out.reports[0].profit, 5 * tables.screws)
  assert.equal(out.stats.extracted_value, 5 * tables.screws)
  assert(e.saved().activeRaid)
  console.log('PASS remains refused as destination, foreign opaque stack refused as source, teammate extracted first')
  await stop(crash)
  await start()
  const [returned, keeper] = await Promise.all(['E', 'F'].map(login))
  const restored = returned.saved(), kept = keeper.saved()
  assert(!restored.activeRaid && !restored.deployment)
  assert.deepEqual(restored.loadout, initial.loadout)
  assert.deepEqual(restored.secure, initial.secure)
  assert.equal(restored.money, initial.money)
  assert.equal(restored.mail.length, 1)
  assert.equal(restored.mail[0].money, 5000)
  assert.equal(restored.reports.length, 0)
  assert.equal(restored.stats.extracted_value ?? 0, 0)
  assert(!inventory(restored).some(item => item.id === 'screws' || item.id === 'battery'))
  assert.deepEqual(kept.loadout, out.loadout)
  assert.deepEqual(kept.secure, out.secure)
  assert.deepEqual(kept.reports, out.reports)
  assert.equal(units(inventory(kept)), 5)
  assert.equal(kept.stats.extracted_value, 5 * tables.screws)
  assert.equal(kept.mail.length, 0)
  console.log('PASS donor void and settled teammate ownership after', crash ? 'crash' : 'stop')
  await stop()
}

async function run () {
  const tables = fixtures()
  await start()
  await transfer(tables)
  await recovery(tables)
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
