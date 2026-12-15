// node tools/minestom/short-crate-test.js after installDist. No pack download or external server.
const assert = require('node:assert/strict')
const { execFileSync, spawn, spawnSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const host = '127.0.0.1', port = 27131
const pack = require('./model-pack')(port)
const prefix = 'Page' + randomBytes(4).toString('hex')
const clients = new Set()
const model = item => item?.componentMap.get('item_model')?.data
const label = item => JSON.stringify(item?.components || [])
const all = 'craftov:ui/info_take_all'
const carry = '已放入行动背包'
const file = name => path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(name) + '.json')
let cwd, child, failure, closed, stopping, log = ''

function fixtures () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  cwd = fs.mkdtempSync(path.join(root, 'build/short-crate-bot-'))
  // Only the disposable classpath overlay changes. Guaranteed extra drops are appended
  // in table order. Give every cell a different real model, including matching page offsets.
  const ids = JSON.parse(execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import json, shutil, sys, yaml
root = Path(sys.argv[1])
src = root/'build/world-content'
out = Path('content')
(out/'maps').mkdir(parents=True)
base = yaml.safe_load((src/'maps/proving.yml').read_text())
for name in (base['template'], 'craftov_lobby'):
    shutil.copytree(src/'templates'/name, out/'templates'/name)
exit = next(e for e in base['extracts'] if e['type']=='ALWAYS')
exit.update(seconds=1, x=106.5, y=65, z=8.5)
base.update(id='pages', test=False, ai=[], bosses=[], switches=[], extracts=[exit])
base['spawns'] = [dict(group=i, x=106.5, y=65, z=13.5) for i in range(1,5)]
base['containers'] = [dict(type='crate', x=x, y=65, z=13.5) for x in (104.5,108.5)]
(out/'maps/pages.yml').write_text(yaml.safe_dump(base,allow_unicode=True))
overlay = Path('fixture/content')
overlay.mkdir(parents=True)
config, loot, items = [yaml.safe_load((root/'src/main/resources'/(name+'.yml')).read_text()) for name in ('config','loot','items')]
config['ai']['operator-chance'] = [0,0,0]
config['search']['seconds'] = {k:0.25 for k in ('WHITE','GREEN','BLUE','PURPLE','GOLD','RED')}
ids = [key for key,item in items['items'].items() if item.get('category')=='VALUABLE'][:29]
assert len(ids)==29
for key in ids:
    item=items['items'][key]
    assert item.get('model',key)==key
    item.update(stack=1, size=1)
loot['containers']['crate'].update(rows=4, items=[0,0], categories={'COLLECTIBLE':1}, rarity={'RED':1})
loot['jackpots'] = dict.fromkeys(ids,1.0)
for key,data in [('config',config),('loot',loot),('items',items)]:
    (overlay/(key+'.yml')).write_text(yaml.safe_dump(data,allow_unicode=True,sort_keys=False))
print(json.dumps(ids))
`, root], { cwd, encoding: 'utf8' }))
  assert.equal(new Set(ids).size, 29)
  fs.mkdirSync(path.dirname(file(prefix)), { recursive: true })
  for (const suffix of 'AB') {
    const name = prefix + suffix
    fs.writeFileSync(file(name), JSON.stringify({ name, uuid: nameToMcOfflineUUID(name), receivedStarter: true,
      briefed: true, tutorialDone: true, level: 8, money: 150000, autoInsure: false, secureTier: 1,
      stash: [], secure: [], loadout: { 36: { id: 'pack_3', amount: 1 }, 37: { id: 'rig_3', amount: 1 } },
      taskDay: Math.floor((Date.now() - 14400000) / 86400000),
      tasks: ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 10 })) }), { flag: 'wx' })
  }
  return ids
}

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

async function wait (check, what, timeout = 16000) {
  const end = Date.now() + timeout
  while (true) {
    if (failure) throw failure
    if (closed && !stopping) throw Error('Unexpected server exit')
    const result = check()
    if (result) return result
    if (Date.now() > end) throw Error('Timeout: ' + what)
    await sleep(20)
  }
}

async function start () {
  assert.deepEqual(listener(), [], '27131 already in use')
  const cp = path.join(cwd, 'fixture') + path.delimiter + path.join(lib, '*')
  child = spawn('java', ['-Djava.awt.headless=true', '-Duser.timezone=UTC', '-cp', cp,
    'net.infnetwork.snowball.craftov.minestom.Server'], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8', TZ: 'UTC',
    ...pack.env, CRAFTOV_CONTENT: 'content', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2'
  } })
  child.once('close', () => { closed = true })
  child.once('error', e => { failure = e })
  child.stdin.on('error', e => { if (!stopping) failure = e })
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', s => { log += s })
  await wait(() => log.includes(`${host}:${port} maps=[pages]`), 'own server', 45000)
}

async function login (suffix, layout, size) {
  assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host, port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  const ready = pack.attach(bot)
  clients.add(bot)
  bot.lines = []
  bot.on('messagestr', (s, type) => { if (type !== 'game_info') bot.lines.push(s) })
  bot.on('kicked', reason => { if (!stopping) failure = Error(JSON.stringify(reason)) })
  bot.on('error', e => { failure = e })
  bot.once('end', () => {
    clients.delete(bot)
    if (!stopping) failure ||= Error('Disconnected ' + username)
  })
  for (const kind of ['window_items', 'set_slot']) bot._client.on(kind, packet => {
    const page = bot.currentWindow
    if (!page || packet.windowId !== page.id) return
    page.state = packet.stateId
    if (kind === 'window_items') page.syncs = (page.syncs || 0) + 1
  })
  bot.on('windowOpen', page => {
    if (layout === 'compact' && page.inventoryStart > 27) failure = Error(`Compact window has ${page.inventoryStart} slots`)
  })
  bot.expect = (text, mark = 0) => wait(() => bot.lines.slice(mark).find(s => s.includes(text)), username + ' ' + text)
  bot.saved = () => JSON.parse(fs.readFileSync(file(username), 'utf8'))
  await bot.expect('独立测试档案')
  await wait(ready, 'pack status')
  bot.chat('/cv menu ' + layout)
  const menu = await wait(() => current(bot), layout + ' terminal')
  assert.equal(menu.inventoryStart, size)
  bot.closeWindow(menu)
  return bot
}

const current = bot => bot.currentWindow?.syncs && bot.currentWindow
const ticket = page => ({ id: page.id, state: page.state })
const stack = id => 'craftov:' + id
const items = (page, n) => page.slots.slice(0, n).map(model)
const hot = (page, key) => page.slots[page.inventoryStart + 27 + key]
function click (bot, page, slot, mouseButton = 0, mode = 0) {
  assert(Number.isInteger(page.state))
  bot._client.write('window_click', { windowId: page.id, stateId: page.state, slot, mouseButton, mode,
    changedSlots: [], cursorItem: null })
}

async function search (bot, x = 104.5) {
  const hit = await wait(() => Object.values(bot.entities).find(e => e.name === 'interaction' &&
    Math.hypot(e.position.x - x, e.position.y - 65, e.position.z - 13.5) < 0.1), 'shared crate')
  await bot.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  return wait(() => current(bot), 'crate opens')
}

function checkPage (page, ids, second) {
  assert.equal(page.inventoryStart, 27)
  const shown = ids.slice(second ? 18 : 0, second ? 36 : 18)
  assert.deepEqual(items(page, 18), Array.from({ length: 18 }, (_, i) => shown[i] && stack(shown[i])))
  for (let i = 0; i < shown.length; i++) assert.equal(page.slots[i].count, 1)
  assert.equal(model(page.slots[22]), all)
  assert(label(page.slots[second ? 18 : 26]).includes(second ? '上一页' : '下一页'))
  assert(!page.slots[second ? 26 : 18], 'no arrow beyond the last or first page')
}

async function turn (bot, ids, second) {
  const from = current(bot)
  click(bot, from, second ? 26 : 18)
  const page = await wait(() => current(bot) && bot.currentWindow !== from && bot.currentWindow, 'turn page')
  checkPage(page, ids, second)
  return page
}

// A rejected window/revision must actively resync the same contents. Silence is not a pass.
async function delayed (bot, old, slot, button = 0, mode = 0) {
  const page = current(bot), syncs = page.syncs
  assert.notDeepEqual(ticket(page), old)
  const before = items(page, page.slots.length)
  click(bot, old, slot, button, mode)
  await wait(() => page.syncs > syncs, 'stale click resync')
  assert.equal(current(bot), page)
  assert.deepEqual(items(page, page.slots.length), before)
}

async function fullView (bot, ids) {
  const page = await wait(() => {
    const w = current(bot)
    if (!w || model(w.slots[ids.length - 1]) !== stack(ids.at(-1))) return false
    // With exactly 26 entries the next cell is the take-all control, not empty padding.
    return w.slots.slice(ids.length, w.inventoryStart - 1).every(item => !item) && w
  }, 'regular viewer sees ' + ids.length + ' items')
  assert.equal(page.inventoryStart, Math.ceil((ids.length + 1) / 9) * 9)
  assert.equal(model(page.slots[page.inventoryStart - 1]), all)
  assert.deepEqual(items(page, ids.length), ids.map(stack))
  return page
}

async function select (bot, slot) {
  const page = current(bot), before = ticket(page)
  const mark = bot.lines.length
  click(bot, before, slot, 1, 1)
  await bot.expect('已选中', mark)
  await wait(() => page.state !== before.state, 'selection revision')
  assert.equal(current(bot), page)
  assert.equal(page.slots[slot].componentMap.get('enchantment_glint_override')?.data, true)
  return ticket(page)
}

async function extract (bot) {
  assert(!bot.currentWindow)
  const { x, z } = bot.entity.position
  await bot.look(Math.atan2(x - 106.5, z - 8.5), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - 106.5, bot.entity.position.z - 8.5) < 1.2, 'exit')
  } finally { bot.clearControlStates() }
  await bot.expect('撤离成功')
}

function checkSaved (bot, expected, secure) {
  const p = bot.saved()
  assert(!p.activeRaid && !p.deployment)
  assert.equal(p.reports.length, 1)
  assert.equal(p.loadout[36].id, 'pack_3')
  assert.equal(p.loadout[37].id, 'rig_3')
  assert.deepEqual(p.secure.map(x => [x.id, x.amount]), secure.map(id => [id, 1]))
  const carried = Object.values(p.loadout).map(i => [i.id, i.amount])
  assert.deepEqual(carried.sort(), [...expected, 'pack_3', 'rig_3'].map(id => [id, 1]).sort())
  assert.deepEqual([...p.stash, ...p.mailbox], [])
  assert(![...Object.values(p.loadout), ...p.secure].some(i => i.test || i.contents?.length))
}

async function run () {
  fs.accessSync(path.join(lib, 'minestom.jar'), fs.constants.R_OK)
  const ids = fixtures()
  await start()
  const [a, b] = await Promise.all([login('A', 'compact', 27), login('B', 'chest', 54)])
  for (const bot of [a, b]) bot.chat('/cv queue pages NORMAL')
  await Promise.all([a, b].map(bot => bot.expect('· pages · 小队')))
  assert(a.saved().activeRaid && a.saved().activeRaid === b.saved().activeRaid)
  const [early] = await Promise.all([search(a), search(b)])
  assert.equal(early.inventoryStart, 27)
  assert.equal(model(early.slots[17]), 'craftov:ui/search_hidden')
  const hidden = ticket(early)
  click(a, hidden, 17, 7, 2)
  const original = await fullView(b, ids)
  await wait(() => model(current(a)?.slots[17]) === stack(ids[17]), 'first page revealed')
  const first = current(a)
  checkPage(first, ids, false)
  // The shared clock can finish on B's tick before A sees the final update.
  // A stale packet round trip makes A process that update before the navigation test.
  await delayed(a, hidden, 17, 7, 2)
  await delayed(a, hidden, 17, 7, 2)
  assert(!hot(first, 7))
  const old = ticket(first)
  let second = await turn(a, ids, true)
  await delayed(a, old, 0)
  await delayed(a, old, 22)
  assert.equal(current(b), original)
  console.log('PASS hidden slot and stale reveal, compact 18+11 versus regular 29, late pickup and take-all')

  // IDs are shared across viewers. Keep actual first-page packets, since B may
  // have allocated an ID between A opening the crate and A's first page turn.
  const seen = new Map([[old.id, old]])
  let turns = 1
  while (!seen.has(second.id) && turns < 135) {
    const back = await turn(a, ids, false)
    seen.set(back.id, ticket(back))
    second = await turn(a, ids, true)
    turns += 2
  }
  const reused = seen.get(second.id)
  assert(reused, 'expected a first-page ID to recur on the second page')
  assert.notEqual(second.state, reused.state)
  await delayed(a, reused, 0)
  await delayed(a, reused, 22)
  checkPage(second, ids, true)
  assert(!a.lines.some(s => s.includes('已放入')))
  console.log('PASS', turns, 'page turns, reused window ID rejected by state, no transfer')

  // A late placement must not carry the virtual selection through a page turn.
  const selection = await select(a, 4)
  const back = await turn(a, ids, false)
  const target = back.inventoryStart + 27 + 6
  await delayed(a, selection, target)
  assert(!back.slots[target] && !back.selectedItem)
  assert(!back.slots.some(item => item?.componentMap.get('enchantment_glint_override')?.data))
  await turn(a, ids, true)
  assert.equal(current(b), original)
  console.log('PASS page turn discards the selection and rejects its delayed lower-inventory placement')

  const left = ids.slice()
  async function take (slot, button, mode, message) {
    const before = ticket(current(a))
    const mark = a.lines.length
    click(a, before, slot, button, mode)
    click(a, before, slot, button, mode)
    const [id] = left.splice(18 + slot, 1)
    await a.expect(message, mark)
    await fullView(b, left)
    const page = await wait(() => current(a) && current(a).id !== before.id && current(a), 'new compact snapshot')
    assert.equal(a.lines.slice(mark).filter(s => s.includes(message)).length, 1)
    if (left.length > 26) checkPage(page, left, true)
    await delayed(a, before, slot)
    return id
  }
  const plain = await take(1, 0, 0, carry)
  const keyed = await take(0, 7, 2, '已放入快捷栏第 8 格')
  assert.equal(model(hot(current(a), 7)), stack(keyed))
  const paged = ticket(current(a))
  const secured = await take(2, 0, 1, '已放入安全箱')
  const flat = current(a)
  assert.equal(flat.inventoryStart, 27)
  assert.deepEqual(items(flat, 26), left.map(stack))
  assert.equal(model(flat.slots[26]), all)
  await delayed(a, paged, 22)
  await delayed(a, paged, 18)
  assert.deepEqual(items(flat, 26), left.map(stack))
  console.log('PASS page-two click, number key, direct secure and duplicate rejection:', plain, keyed, secured)
  click(b, current(b), 26)
  await b.expect(carry)
  await wait(() => !a.currentWindow && !b.currentWindow, 'shared empty after regular take-all')
  console.log('PASS 27 to 26 items, old controls cannot take newly exposed loot, shared empty closes both')

  // Also exercise a late viewer entering an already revealed crate. The two clients
  // can otherwise receive the last search revision on different server ticks.
  await search(b, 108.5)
  await fullView(b, ids)
  checkPage(await search(a, 108.5), ids, false)
  const next = await turn(a, ids, true)
  await delayed(a, paged, 22)
  // Positive control for the lower-inventory packet, now using the live selection.
  const key = [6, 5, 4, 3].find(k => !hot(next, k))
  assert(Number.isInteger(key))
  const selected = await select(a, 4)
  const placementMark = a.lines.length
  click(a, selected, next.inventoryStart + 27 + key)
  await a.expect('已放置物资', placementMark)
  const remaining = ids.slice()
  const [placed] = remaining.splice(18 + 4, 1)
  await fullView(b, remaining)
  const final = await wait(() => current(a) && current(a) !== next && current(a), 'lower placement')
  assert.equal(model(hot(final, key)), stack(placed))
  checkPage(final, remaining, true)
  await delayed(a, selected, next.inventoryStart + 27 + key)
  const mark = a.lines.length
  click(a, final, 22)
  click(a, final, 22)
  await a.expect(carry, mark)
  await wait(() => !a.currentWindow && !b.currentWindow, 'all revealed pages collected')
  assert.equal(a.lines.slice(mark).filter(s => s.includes(carry)).length, 1)
  await Promise.all([a, b].map(extract))
  stopping = true
  for (const bot of clients) bot.quit()
  await wait(() => !clients.size, 'logout')
  child.stdin.write('stop\n')
  await wait(() => closed, 'stop', 30000)
  assert.equal(child.exitCode, 0)
  assert.deepEqual(listener(), [])
  assert(!log.includes(' ERROR '), log.slice(-2000))
  checkSaved(a, [plain, keyed, ...ids], [secured])
  checkSaved(b, left, [])
  assert.equal(a.saved().loadout[7].id, keyed)
  assert.equal(a.saved().loadout[key].id, placed)
  console.log('PASS second-page take-all, two extractions, exact per-player IDs and counts for 58 items, port released')
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, JSON.stringify([...clients].map(bot => [bot.username, bot.lines.slice(-6), current(bot) &&
    [ticket(current(bot)), items(current(bot), current(bot).inventoryStart)]])), log.slice(-2200))
}).finally(async () => {
  stopping = true
  for (const bot of clients) bot.quit()
  if (child && !closed && child.pid) {
    const ended = new Promise(resolve => child.once('close', resolve))
    if (child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await ended
  }
  if (cwd && (!child?.pid || closed)) fs.rmSync(cwd, { recursive: true, force: true })
})
