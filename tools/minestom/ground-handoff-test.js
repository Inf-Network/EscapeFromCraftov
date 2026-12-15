// node tools/minestom/ground-handoff-test.js after installDist and tools/bot npm ci.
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
const packs = process.argv.includes('--packs')
const zero = process.argv.includes('--zero')
const live = process.argv.includes('--live')
assert(!zero || live, '--zero requires --live')
assert(!live || (packs && !crash), '--live requires --packs and a normal close')
const port = packs ? 26547 : 26431
const modelPack = require('./model-pack')(port)
const host = '127.0.0.1'
const tag = 'Floor' + randomBytes(4).toString('hex')
const clients = new Set()
const opened = new WeakSet()
const points = { crate: [104.5, 13.5] }
if (packs) points.safe = [108.5, 13.5]
const screws = 'craftov:screws'
let cwd, server, interrupted

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(tag + suffix) + '.json')
}

function fixtures () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use an independent worktree')
  fs.accessSync(path.join(lib, 'minestom.jar'), fs.constants.R_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/ground-handoff-'))
  // Keep the real stack sizes, values, secure rules and pity thresholds. Five rolls of 1–3
  // screws guarantee at least one full stack. Only the test server sees these item pools.
  const price = Number(execFileSync('python3', ['-B', '-c', `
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
light=next(e for e in base['extracts'] if e['type']=='NO_BACKPACK')
light.update(seconds=2,x=106.5,y=65,z=18.5)
base.update(id='handoff', test=False, ai=[], bosses=[], switches=[], extracts=[exit,light] if 'safe' in json.loads(sys.argv[2]) else [exit])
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
if 'safe' in json.loads(sys.argv[2]):
    config['insurance'].update({'loss-chance':int(sys.argv[3]), 'return-minutes':0})
    loot['containers']['safe'].update(items=[1,1],categories={'BACKPACK':1},rarity={'WHITE':1})
loot['containers']['crate'].update(items=[5,5],categories={'VALUABLE':1},rarity={'WHITE':1})
for key,item in items['items'].items():
    if (item.get('category','VALUABLE'),item.get('rarity','WHITE')) == ('VALUABLE','WHITE'):
        if key != 'screws': item['lootable']=False
for key,data in [('config',config),('loot',loot),('items',items)]:
    (overlay/(key+'.yml')).write_text(yaml.safe_dump(data,allow_unicode=True,sort_keys=False))
assert items['items']['screws']['stack']==5
print(items['items']['screws']['value'])
`, root, JSON.stringify(points), zero ? '1' : '0'], { cwd, encoding: 'utf8' }))
  assert(price > 0)
  fs.mkdirSync(path.dirname(file('A')), { recursive: true })
  for (const suffix of 'ABCDE') {
    const name = tag + suffix
    const loadout = {}, secure = []
    if (suffix === 'A' || suffix === 'E') {
      loadout[7] = { id: 'tape', amount: 5 }
    }
    if (suffix === 'B') {
      // Every ordinary carry cell and every secure cell is occupied. Each has room for one screw.
      loadout[3] = { id: 'screws', amount: 4 }
      for (let slot = 4; slot <= 7; slot++) loadout[slot] = { id: 'tape', amount: 5 }
      secure.push({ id: 'screws', amount: 4 }, { id: 'tape', amount: 5 }, { id: 'tape', amount: 5 })
    }
    if (suffix === 'E') secure.push({ id: 'pocket_watch', amount: 1 })
    if (packs) {
      for (const slot of Object.keys(loadout)) delete loadout[slot]
      secure.length = 0
      if (suffix === 'A' || suffix === 'D') {
        loadout[36] = { id: 'pack_2', amount: 1, uid: suffix + '-shell' }
        loadout[23] = { id: 'helmet_2', amount: 1, uid: suffix + '-child', dura: 10.5, future: { n: 7 } }
        loadout[26] = { id: 'tape', amount: 3 }
        secure.push({ id: 'battery', amount: 1 })
      }
    }
    const profile = { name, uuid: nameToMcOfflineUUID(name), receivedStarter: true, tutorialDone: true,
      briefed: true, level: 8, money: 150000, autoInsure: packs && (suffix === 'A' || suffix === 'D'), stash: [], loadout, secure, secureTier: 1,
      taskDay: Math.floor((Date.now() - 14400000) / 86400000),
      tasks: ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 20, progress: 0 })) }
    fs.writeFileSync(file(suffix), JSON.stringify(profile), { flag: 'wx' })
  }
  return price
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
  const vanilla = suffix === 'C' || suffix === 'D'
  const modelsReady = vanilla ? () => bot.reply && model(bot.inventory.slots[44]) === 'minecraft:compass' : modelPack.attach(bot)
  if (vanilla) bot._client.once('add_resource_pack', packet => {
    assert.equal(packet.url, modelPack.env.CRAFTOV_PACK_URL)
    bot.reply = result => bot._client.write('resource_pack_receive', { uuid: packet.uuid, result })
    bot.reply(suffix === 'C' ? 1 : 3) // Declined vs. accepted but still waiting for the pack.
  })
  clients.add(bot)
  bot.lines = []
  bot.drops = []
  bot.on('entitySpawn', e => { if (e.name === 'item') bot.drops.push(e.id) })
  // Minestom sends the player inventory separately from the top-only chest packet.
  // Keep the server's last 36 cells across Mineflayer closing/replacing a chest.
  const Item = fromBot('prismarine-item')(bot.registry)
  bot.groundIcons = []
  bot._client.on('entity_metadata', packet => {
    const stack = packet.metadata.find(entry => entry.key === 8 && entry.type === 'item_stack')?.value
    if (stack?.itemId) {
      const item = Item.fromNotch(stack)
      bot.groundIcons.push({ id: packet.entityId, count: item.count, model: model(item) })
    }
  })
  bot.carry = Array(36).fill(null)
  bot.revision = 0
  bot._client.on('window_items', packet => {
    if (packet.windowId === 0) bot.revision = packet.stateId
    if (packet.windowId === 0) bot.carry = packet.items.slice(9, 45).map(item => Item.fromNotch(item))
  })
  bot._client.on('set_slot', packet => {
    if (packet.windowId === 0) bot.revision = packet.stateId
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

async function close (bot) {
  if (bot.currentWindow) bot.closeWindow(bot.currentWindow)
  await sleep(160)
}

// Empty the source completely. Every later transfer is an independent ground interaction.
async function obtain (bot, type = 'crate') {
  const [x, z] = points[type]
  const hit = await wait(() => Object.values(bot.entities).find(e => e.name === 'interaction' &&
    Math.hypot(e.position.x - x, e.position.y - 65, e.position.z - z) < 0.1), 'source crate')
  await bot.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  const page = await wait(() => pageOf(bot) && loot.revealed(bot.currentWindow), 'revealed source')
  const items = top(page)
  if (type === 'safe') assert.deepEqual(items, [['craftov:pack_1', 1]])
  else {
    assert.equal(items.length, 5)
    assert(items.every(([id, n]) => id === screws && n >= 1 && n <= 3))
  }
  const slot = page.slots.slice(0, page.inventoryStart).findIndex(item => model(item) === 'craftov:ui/info_take_all')
  assert(slot >= 0)
  bot._client.write('window_click', { windowId: page.id, stateId: 0, slot, mouseButton: 0,
    mode: 0, changedSlots: [], cursorItem: null })
  await bot.expect('已放入行动背包')
  await wait(() => !bot.currentWindow, 'source rolls exhausted')
  return items.reduce((sum, [, n]) => sum + n, 0)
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

const floor = bot => Object.values(bot.entities).filter(e => e.name === 'item')
const plain = 'minecraft:iron_nugget'
const isScrews = item => [screws, plain].includes(model(item))
const heldUnits = bot => bot.carry.reduce((n, item) => n + (isScrews(item) ? item.count : 0), 0)
const icons = (bot, id) => bot.groundIcons.filter(entry => entry.id === id)
const onGround = '已丢下', picked = '已拾取「'

async function pausePickup (bot) {
  bot.chat('/cv bag')
  await wait(() => pageOf(bot), 'open action bag')
}

function throwSlot (bot, slot, all, stateId = bot.revision) {
  bot._client.write('window_click', { windowId: 0, stateId, slot, mouseButton: all ? 1 : 0,
    mode: 4, changedSlots: [], cursorItem: null })
}

function throwHeld (bot, all) {
  bot._client.write('block_dig', { status: all ? 3 : 4, location: { x: 0, y: 0, z: 0 }, face: 0, sequence: 0 })
}

async function packExit (price) {
  const players = await Promise.all([...'ABCD'].map(login))
  let [a, b, c, d] = players
  const original = a.saved()
  const raids = await Promise.all(players.map(queue))
  assert.equal(new Set(raids).size, 1)
  assert(a.saved().deployment.premium > 0 && d.saved().deployment.premium > 0)
  const unload = '已卸下背包', received = '已拾取并穿戴背包'
  const old = a.revision
  throwSlot(a, 8, false, old)
  throwSlot(a, 8, true, old)
  await a.expect('仅本人可取回')
  await wait(() => floor(b).length === 1, 'one protected pack')
  b.setControlState('sneak', true)
  await b.expect('仅卸下者可取回')
  b.clearControlStates()
  assert.equal(count(a, unload), 1)
  a.quit()
  await wait(() => !clients.has(a), 'disconnect with bag on floor')
  a = await login('A')
  await a.expect('· handoff · 小队')
  a.setControlState('sneak', true)
  await a.expect(received)
  a.clearControlStates()
  await wait(() => floor(b).length === 0, 'reconnected owner retrieved the original bag')
  assert.equal(model(a.carry[23 - 9]), 'craftov:helmet_2')
  assert.equal(a.carry[26 - 9].count, 3)
  const current = a.revision
  throwSlot(a, 8, true, current - 1)
  await sleep(250)
  assert.equal(floor(b).length, 0)
  throwSlot(a, 8, true)
  await a.expect(unload)
  await wait(() => floor(b).length === 1, 'second private drop')
  console.log('PASS one protected pack, rejected rival, reconnect, sparse cells and stale window-zero throw')

  // Reach the actual NO_BACKPACK circle with insured gear, then remove it without leaving the ring.
  const mark = d.lines.length
  await d.look(Math.PI, 0, true)
  d.setControlState('forward', true)
  try { await wait(() => Math.abs(d.entity.position.z - 18.5) < 1, 'light exit') } finally { d.clearControlStates() }
  d.chat('/cv exits')
  await d.expect('无法携带背包', mark)
  await sleep(2300)
  assert.equal(d.saved().activeRaid, raids[0])
  throwSlot(d, 8, false)
  await d.expect(unload)
  await d.expect('撤离成功', mark)
  const light = d.saved()
  assert(light.reports[0].outcome.includes('禁背包'))
  assert(!light.loadout[36] && !light.loadout[23] && !light.loadout[26])
  const uids = zero ? [] : ['D-child', 'D-shell']
  const receipt = p => {
    assert.equal(p.insuranceResults.length, 1)
    const row = p.insuranceResults[0]
    assert.equal(row.raid, raids[0])
    assert.equal(row.eligible, 2)
    assert.equal(row.rolled, uids.length)
    return row
  }
  assert.equal(receipt(light).returned, -1)
  assert.deepEqual(light.claims.map(x => x.item.uid).sort(), uids)
  assert(light.claims.every(x => x.waitingFor === raids[0] && !x.item.insured && !x.item.contents))
  if (!zero) assert.equal(light.claims.find(x => x.item.uid === 'D-child').item.dura, 10.5)
  const notice = `找回 ${uids.length} 件，未找回 ${2 - uids.length} 件`
  assert.equal(count(d, '保险理赔 · '), 0)
  console.log('PASS blocked while worn, NO_BACKPACK exit, two eligible, pending returns', uids.length)

  await obtain(a, 'safe')
  const total = await obtain(a)
  await wait(() => heldUnits(a) === total, 'pack contents')
  const before = a.revision
  b.setControlState('sneak', true)
  c.setControlState('sneak', true)
  throwSlot(a, 8, false, before)
  throwSlot(a, 8, true, before)
  await a.expect('本局其他玩家也可拾取')
  await wait(() => heldUnits(b) + heldUnits(c) === total, 'two contenders, one complete pack')
  for (const bot of [b, c]) bot.clearControlStates()
  const [winner, other] = heldUnits(b) ? [b, c] : [c, b]
  assert.equal(heldUnits(winner), total)
  assert.equal(count(b, received) + count(c, received), 1)
  assert.equal(heldUnits(a) + heldUnits(other), 0)
  const result = await extract(winner)
  assert.equal(result.loadout[36].id, 'pack_1')
  assert.equal(units(inventory(result)), total)
  assert.equal(result.reports[0].profit, total * price + 3000)
  assert(!inventory(result).some(i => i.uid?.startsWith('A-')))
  console.log('PASS contested public pack delivered once, carried out before donor void', total)
  if (live) {
    // A picks the original insured pack back up. D's settled loss must close even with zero rolls.
    const mark = a.lines.length
    a.setControlState('sneak', true)
    await a.expect(received, mark)
    a.clearControlStates()
    const retained = await extract(a)
    assert.equal(retained.loadout[36].uid, 'A-shell')
    assert.equal(retained.loadout[23].uid, 'A-child')
    assert(!retained.loadout[36].insured && !retained.loadout[23].insured)
    assert.equal(retained.claims.length + retained.insuranceResults.length, 0)
    await extract(other)
    await d.expect(notice)
    await wait(() => receipt(d.saved()).announced, 'durable live notice')
    assert.equal(receipt(d.saved()).returned, uids.length)
    assert.equal(count(d, '保险理赔 · '), 1)
    await wait(() => d.saved().mailbox.length === uids.length, 'live delivery')
    assert.deepEqual(d.saved().mailbox.map(i => i.uid).sort(), uids)
    assert.equal(d.saved().claims.length, 0)
    const history = d.lines.length
    d.chat('/cv insurance')
    await d.expect(notice, history)
    await stop()
    await start()
    const again = await login('D')
    await sleep(500)
    assert.equal(count(again, '保险理赔 · '), 0)
    assert.equal(receipt(again.saved()).returned, uids.length)
    assert.deepEqual(again.saved().mailbox.map(i => i.uid).sort(), uids)
    await stop()
    console.log('PASS rewear, live closure, manual history, no duplicate delivery or notice after restart', notice)
    return
  }
  await stop(crash)
  await start()
  const restored = await login('A')
  const final = await login(winner.username.slice(-1))
  const claimed = await login('D')
  const back = restored.saved()
  assert(!back.activeRaid && !back.deployment)
  assert.deepEqual(back.loadout, original.loadout)
  assert.deepEqual(back.secure, original.secure)
  assert.equal(back.money, original.money)
  assert.equal(back.claims.length, 0)
  assert.equal(back.reports.length, 0)
  assert.equal(back.mail.length, 1)
  assert.equal(units(inventory(back)), 0)
  assert.deepEqual(final.saved().loadout, result.loadout)
  assert.equal(final.saved().reports.length, 1)
  await wait(() => claimed.saved().mailbox.length === 2, 'insurance delivery after original raid closed')
  assert.deepEqual(claimed.saved().mailbox.map(i => i.uid).sort(), ['D-child', 'D-shell'])
  assert.equal(claimed.saved().claims.length, 0)
  await claimed.expect(notice)
  await wait(() => receipt(claimed.saved()).announced, 'notice after recovery')
  assert.equal(receipt(claimed.saved()).returned, 2)
  assert.equal(count(claimed, '保险理赔 · '), 1)
  assert.equal(back.insuranceResults.length, 0)
  await stop()
  console.log('PASS original deployment and fees restored, settled items and insurance delivered once', crash ? 'crash' : 'normal')
}

async function transfer (price) {
  const players = await Promise.all([...'ABCD'].map(login))
  const [a, b, c, d] = players
  const raids = await Promise.all(players.map(queue))
  assert.equal(new Set(raids).size, 1)
  const e = await login('E')
  assert.notEqual(await queue(e), raids[0])
  await Promise.all([c, d].map(pausePickup))
  const total = await obtain(a)
  await wait(() => heldUnits(a) === total, 'original roll')
  await a.look(0, -Math.PI / 2, true)
  await sleep(180)
  throwSlot(a, 43, true)
  await a.expect('只能丢下本局')
  assert.equal(a.carry[34].count, 5)
  const cell = a.carry.findIndex(i => model(i) === screws && i.count === 5)
  assert(cell >= 27 && cell < 34)
  const old = a.revision
  // A pending throw for the original tape arrives after screws replace it in the same unheld cell.
  a._client.write('window_click', { windowId: 0, stateId: old, slot: 43, mouseButton: cell - 27,
    mode: 2, changedSlots: [], cursorItem: null })
  await wait(() => model(a.carry[34]) === screws, 'ordinary window 0 swap')
  assert.notEqual(a.quickBarSlot, 7)
  throwSlot(a, 43, true, old)
  await sleep(220)
  assert.equal(count(a, onGround), 0, 'late throw consumed the replacement stack')
  assert.equal(heldUnits(a), total)
  assert.equal(a.carry[34].count, 5)
  assert(a.revision > 0 && a.revision !== old)
  console.log('PASS delayed window 0 throw rejected after swapping the unheld slot', old, a.revision)
  throwSlot(a, 43, true)
  throwSlot(a, 43, true)
  await a.expect(onGround)
  await wait(() => floor(b).length === 1 && heldUnits(a) === total - 5, 'one dropped stack')
  assert.equal(count(a, onGround), 1)
  const id = floor(b)[0].id
  a.quit()
  await wait(() => !clients.has(a), 'donor disconnect')
  await b.expect('地面还剩 4 件')
  await b.expect('没有合适的空位')
  assert.equal(heldUnits(b), 5)
  assert.equal(floor(b).length, 1)
  await wait(() => [b, c, d].every(bot => icons(bot, id).at(-1)?.count === 4), 'same ground remainder')
  for (const bot of [c, d]) {
    assert.deepEqual(icons(bot, id).map(x => [x.model, x.count]), [[plain, 5], [plain, 4]])
  }
  assert.deepEqual(icons(b, id).filter(x => x.model === screws).map(x => x.count), [5, 4])
  assert.equal(icons(b, id).at(-1).model, screws)
  const pending = d.currentWindow
  d.reply(4)
  d.reply(0)
  await wait(() => icons(d, id).at(-1)?.model === screws, 'late pack success on existing ground item')
  assert.equal(icons(d, id).at(-1).count, 4)
  assert.equal(d.currentWindow, pending)
  assert.equal(icons(c, id).at(-1).model, plain)
  assert.equal(floor(d)[0].id, id)
  console.log('PASS one entity, vanilla and custom models, partial quantity and late pack success')
  assert.equal(e.drops.length, 0)
  assert.equal(heldUnits(e), 0)
  console.log('PASS departure stock refused, stale click, partial pickup, offline donor, isolated raid')

  await Promise.all([c, d].map(close))
  await wait(() => heldUnits(c) + heldUnits(d) === 4 && !floor(b).length, 'contested remainder')
  assert.equal(count(c, picked) + count(d, picked), 1)
  const [winner, other] = heldUnits(c) ? [c, d] : [d, c]
  assert.equal(heldUnits(winner), 4)
  const slot = winner.carry.findIndex(isScrews) - 27
  assert(slot >= 3 && slot < 8)
  winner.setQuickBarSlot(slot)
  await winner.look(0, -Math.PI / 2, true)
  await sleep(220)
  throwHeld(winner, false)
  await winner.expect(onGround)
  await wait(() => heldUnits(winner) === 3, 'one unit dropped')
  throwHeld(winner, true)
  await wait(() => heldUnits(winner) === 0 && floor(other).length === 2, 'remaining three dropped separately')
  await pausePickup(winner)
  await wait(() => heldUnits(other) === 4 && !floor(other).length, 'relay pickup')
  assert.equal(count(other, picked), 2)
  assert(!c.groundIcons.some(i => i.model?.startsWith('craftov:')), 'custom ground item leaked to declined connection')
  assert.equal(e.drops.length, 0)
  console.log('PASS one winner, Q one, Ctrl+Q remainder, no merging or duplicate receipts')

  const back = await login('A')
  await back.expect('· handoff · 小队')
  await wait(() => heldUnits(back) === total - 5, 'donor resumes without transferred units')
  assert.equal(back.saved().activeRaid, raids[0])
  const results = await Promise.all([b, other, winner].map(extract))
  for (const [index, p] of results.entries()) {
    const expected = [1, 4, 0][index] * price
    assert.equal(p.reports.length, 1)
    assert.equal(p.reports[0].profit, expected)
    assert.equal(p.stats.extracted_value ?? 0, expected)
    assert.equal(p.luck.raids[0].qualified, false)
    assert.equal(p.luck.raids[0].net, expected)
    assert.equal(p.tasks.find(t => t.kind === 'SEARCH').progress, 0)
  }
  assert.deepEqual(results.map(p => units(inventory(p))), [9, 4, 0])
  assert.equal(heldUnits(back) + results.reduce((n, p) => n + units(inventory(p)), 0), total + 8)
  await stop(crash)
  await start()
  const restored = await login('A')
  const final = await login(other.username.slice(-1))
  const p = restored.saved()
  assert(!p.activeRaid && !p.deployment)
  assert.equal(units(inventory(p)), 0)
  assert.equal(p.loadout[7].amount, 5)
  assert.equal(units(inventory(final.saved())), 4)
  assert.equal(final.saved().reports.length, 1)
  await stop()
  console.log('PASS original raid resumes, no search credit, extraction before donor void, restart', crash ? 'crash' : 'normal')
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
async function run () {
  const price = fixtures()
  await start()
  if (packs) await packExit(price)
  else await transfer(price)
}
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(b => [b.username, b.lines.slice(-5), heldUnits(b), floor(b).map(e => e.position)]), server?.log.slice(-2000))
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
