// Run after installDist and tools/bot npm ci. Only the temporary game and profiles are writable.
const assert = require('node:assert/strict')
const { spawn, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const os = require('node:os')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const loot = require('./loot-window')
const root = path.resolve(__dirname, '../..')
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const port = 26301
const modelPack = require('./model-pack')(port)
const tag = 'Direct' + randomBytes(4).toString('hex')
const online = new Set()
const opened = new WeakSet()
const success = '已放入安全箱'
const failure = '无法存入安全箱'
const active = 'craftov:ui/search_active'
const hidden = 'craftov:ui/search_hidden'
const sample = 'craftov:urine_purifier'
const chip = 'craftov:master_chip'
const points = { vault: [104.5, 13.5], safe: [108.5, 13.5], crate: [106.5, 11.5], test_meds: [106.5, 15.5] }
let cwd, server, interrupted

function fixtures () {
  fs.accessSync(path.join(lib, 'minestom.jar'), fs.constants.R_OK)
  cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'craftov-direct-secure-'))
  // Keep the actual item definitions, roll quantities and cell sizes. The two players
  // see the same stock, but only A starts at the hard threshold for a private award.
  const tables = JSON.parse(execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import json, shutil, sys, yaml
root = Path(sys.argv[1])
src = root/'build/world-content'
resources = root/'src/main/resources'
out = Path('content')
(out/'maps').mkdir(parents=True)
base = yaml.safe_load((src/'maps/proving.yml').read_text())
name = base['template']
shutil.copytree(src/'templates'/name, out/'templates'/name)
base.update(id='direct',test=False,ai=[],bosses=[],switches=[],extracts=[base['extracts'][0]])
base['extracts'][0]['seconds'] = 1
base['spawns'] = [dict(group=i,x=106.5,y=65,z=13.5) for i in (1,2)]
base['containers'] = [dict(type=t,x=x,y=65,z=z) for t,(x,z) in json.loads(sys.argv[2]).items()]
(out/'maps/direct.yml').write_text(yaml.safe_dump(base,allow_unicode=True))
overlay = Path('fixture/content')
overlay.mkdir(parents=True)
config = yaml.safe_load((resources/'config.yml').read_text())
config['search']['seconds'].update(RED=0.35,WHITE=0.35,PURPLE=2.0)
loot = yaml.safe_load((resources/'loot.yml').read_text())
loot['jackpots'] = {'master_chip':0.0}
for key,count,category,rarity in [('vault',1,'COLLECTIBLE','RED'),('safe',1,'AMMO','WHITE'),('crate',3,'COLLECTIBLE','PURPLE')]:
    loot['containers'][key].update(items=[count,count],categories={category:1},rarity={rarity:1})
for key,data in [('config',config),('loot',loot)]:
    (overlay/(key+'.yml')).write_text(yaml.safe_dump(data,allow_unicode=True))
items = yaml.safe_load((resources/'items.yml').read_text())['items']
pool = {k:v['value'] for k,v in items.items() if v['category']=='AMMO' and v['rarity']=='WHITE' and v.get('lootable',True)}
print(json.dumps(dict(pool=pool, chip=items['master_chip']['value'], sample=items['urine_purifier']['value'],
    gear=[config['starter']['loadout'][str(i)].split(':')[0] for i in (0,1)])))
`, root, JSON.stringify(points)], { cwd, encoding: 'utf8' }))
  const pool = Object.keys(tables.pool)
  assert.equal(pool.length, 2)
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  for (const suffix of ['A', 'B', 'C', 'D']) {
    const name = tag + suffix
    const uuid = nameToMcOfflineUUID(name)
    const loadout = {}
    for (let i = 0; i < 2; i++) loadout[i] = { id: tables.gear[i], amount: 1, uid: `${name}-${i}` }
    for (let i = 3; i <= 7; i++) loadout[i] = { id: 'tape', amount: 5 }
    const secure = suffix === 'A' ? [...pool.map(id => ({ id, amount: 29 })), { id: 'pocket_watch', amount: 1, uid: 'kept' }] : []
    const record = { name, uuid, level: 8, money: 150000, receivedStarter: true, tutorialDone: true, briefed: true,
      loadout, stash: [], secure, secureTier: suffix === 'A' ? 2 : 4,
      taskDay: Math.floor((Date.now() - 14400000) / 86400000),
      tasks: ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 20, progress: 0 })),
      luck: { jackpots: suffix === 'A' ? { master_chip: 1000 } : {}, future: { keep: [null, 7] } } }
    fs.writeFileSync(path.join(cwd, 'minestom-data/players', uuid + '.json'), JSON.stringify(record), { flag: 'wx' })
  }
  return tables
}

async function wait (check, description, timeout = 15000) {
  const end = Date.now() + timeout
  while (true) {
    if (interrupted || server.error) throw interrupted || server.error
    if (!server.stopping && (server.closed || server.child.exitCode != null)) throw Error('Private server exited')
    const result = check()
    if (result) return result
    if (Date.now() >= end) throw Error(`Timeout waiting for ${description}`)
    await sleep(25)
  }
}

async function start () {
  assert(!server || server.closed)
  const cp = path.join(cwd, 'fixture') + path.delimiter + path.join(lib, '*')
  const child = spawn('java', ['-Djava.awt.headless=true', '-Duser.timezone=UTC', '-cp', cp,
    'net.infnetwork.snowball.craftov.minestom.Server'], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8', TZ: 'UTC',
    ...modelPack.env,
    CRAFTOV_CONTENT: 'content', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2',
    CRAFTOV_MAX_SQUADS: '2', CRAFTOV_RECONNECT_SECONDS: '20'
  } })
  const run = { child, log: '', stdout: '' }
  server = run
  child.once('close', () => { run.closed = true })
  child.once('error', error => { run.error = error })
  child.stdin.on('error', error => { run.error = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => {
      run.log = (run.log + text).slice(-10000)
      if (stream === child.stdout) run.stdout += text
    })
  }
  await wait(() => run.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=[direct]`)), 'own listener', 45000)
}

async function stop () {
  server.stopping = true
  server.child.stdin.write('stop\n')
  await wait(() => server.closed && !online.size, 'shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
  assert(!server.log.includes(' ERROR '), server.log)
}

async function login (suffix) {
  const username = tag + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, auth: 'offline', version: '1.21.11', viewDistance: 'tiny', logErrors: false })
  const modelsReady = modelPack.attach(bot)
  online.add(bot)
  bot.lines = []
  bot.on('windowOpen', page => opened.add(page))
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  bot.on('error', error => { bot.failure = error })
  bot.once('end', () => online.delete(bot))
  bot.expect = (text, from = 0) => wait(() => {
    if (bot.failure) throw bot.failure
    assert(online.has(bot), `Disconnected ${username}`)
    return bot.lines.slice(from).find(line => line.includes(text))
  }, username + ' ' + text)
  await bot.expect('独立测试档案')
  await wait(modelsReady, 'Craftov pack and inventory projection')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  bot.saved = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json'), 'utf8'))
  return bot
}

const model = item => item?.componentMap.get('item_model')?.data
const windowOf = bot => opened.has(bot.currentWindow) && bot.currentWindow
const cells = bot => windowOf(bot) ? loot.stacks(bot.currentWindow).map(item => [model(item), item.count]) : []
const moved = bot => bot.lines.filter(line => line.includes(success)).length
const title = page => JSON.stringify(page.title)

async function close (bot) {
  if (bot.currentWindow) bot.closeWindow(bot.currentWindow)
  await sleep(170)
}

async function search (bot, type, complete = true) {
  assert(!bot.currentWindow)
  const [x, z] = points[type]
  const hit = await wait(() => Object.values(bot.entities).find(e => e.name === 'interaction' &&
    Math.hypot(e.position.x - x, e.position.y - 65, e.position.z - z) < 0.1), type + ' hitbox')
  await bot.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  return wait(() => windowOf(bot) && (!complete || loot.revealed(bot.currentWindow)) && bot.currentWindow, type + ' inventory')
}

async function shift (bot, slot, expected = success) {
  const before = bot.lines.length
  await bot.clickWindow(slot, 0, 1)
  await bot.expect(expected, before)
}

function replayShift (bot, page, slot) {
  bot._client.write('window_click', { windowId: page.id, stateId: 0, slot, mouseButton: 0, mode: 1,
    changedSlots: [], cursorItem: null })
}

async function deploy (bot) {
  bot.chat('/cv queue direct NORMAL')
  await bot.expect('· direct · 小队')
  const raid = bot.saved().activeRaid
  assert(raid)
  bot.chat('/cv bag')
  const page = await wait(() => windowOf(bot), 'full carry inventory')
  assert(title(page).includes('行动背包 7/7'), title(page))
  await close(bot)
  return raid
}

async function personal (a, b, raid) {
  const old = await search(a, 'vault')
  await search(b, 'vault')
  const shared = cells(b)
  assert.equal(shared.length, 1)
  assert.deepEqual(cells(a), [...shared, [chip, 1]])
  assert(JSON.stringify(old.slots[1].components).includes('直接存入安全箱'))
  const mark = a.lines.length
  await a.clickWindow(1, 0, 0)
  await a.expect('没有合适的空位', mark)
  await wait(() => windowOf(a) && a.currentWindow !== old && cells(a).length === 2, 'failed ordinary pickup redraw')
  const prior = a.currentWindow
  await shift(a, 1)
  await wait(() => windowOf(a) && a.currentWindow !== prior && cells(a).length === 1, 'private offer consumed')
  replayShift(a, prior, 1)
  await sleep(200)
  assert.deepEqual(cells(a), shared)
  assert.deepEqual(cells(b), shared)
  assert.equal(moved(a), 1)
  await close(b)
  a.quit()
  await wait(() => !online.has(a), 'owner disconnected')
  await sleep(350)
  a = await login('A')
  await a.expect('· direct · 小队')
  assert.equal(a.saved().activeRaid, raid)
  await search(a, 'vault')
  assert.deepEqual(cells(a), shared)
  await close(a)
  console.log('PASS full carry blocked ordinary pickup, private shift stored once, peer and reconnect see shared stock only')
  return a
}

async function partial (a, b, tables) {
  const page = await search(a, 'safe')
  await search(b, 'safe')
  const [[key, total]] = cells(a)
  const id = key.replace(/^craftov:/, '')
  assert(Object.hasOwn(tables.pool, id) && total > 1)
  assert.deepEqual(cells(b), [[key, total]])
  await shift(a, 0)
  await wait(() => [a, b].every(bot => cells(bot)[0]?.[1] === total - 1), 'both windows show exact remainder')
  replayShift(a, page, 0)
  await shift(a, 0, failure)
  await wait(() => cells(a)[0]?.[1] === total - 1, 'full secure rejection retains source')
  assert.equal(moved(a), 1)
  assert.deepEqual(cells(b), [[key, total - 1]])
  await shift(b, 0)
  await wait(() => !a.currentWindow && !b.currentWindow, 'both windows close on depletion')
  console.log('PASS shared partial', id, { offered: total, owner: 1, peer: total - 1 })
  return { id, total }
}

async function progressive (a, b) {
  const old = await search(b, 'crate', false)
  const first = page => page.slots.slice(0, 3).map(model)
  assert.deepEqual(first(old), [active, hidden, hidden])
  const count = moved(b)
  await b.clickWindow(0, 0, 1)
  await wait(() => windowOf(b) === old && first(old)[0] === sample, 'first real item in the original window')
  assert.equal(moved(b), count, 'a scan placeholder cannot enter the secure case')
  assert.deepEqual(first(old), [sample, active, hidden])
  const all = old.slots.slice(0, old.inventoryStart).findIndex(item => model(item) === 'craftov:ui/info_take_all')
  assert(all > 2)
  replayShift(b, old, all)
  replayShift(b, old, 1)
  await b.clickWindow(2, 0, 1)
  await sleep(160)
  await close(b)
  replayShift(b, old, 0)
  await sleep(2200)
  assert.equal(moved(b), count)
  const reopened = await search(b, 'crate', false)
  assert.deepEqual(first(reopened), [sample, active, hidden])
  await search(a, 'crate', false)
  await shift(a, 0, failure)
  await wait(() => cells(a)[0]?.[0] === sample, 'rejected item stays in crate')
  await shift(b, 0)
  await wait(() => [a, b].every(bot => windowOf(bot) && model(bot.currentWindow.slots[0]) === active), 'shared only revealed slot removed')
  await wait(() => [a, b].every(bot => windowOf(bot) && loot.revealed(bot.currentWindow)), 'remaining reveals')
  assert.deepEqual(cells(a), [[sample, 1], [sample, 1]])
  assert.deepEqual(cells(b), cells(a))
  assert.equal(moved(b), count + 1)
  await Promise.all([close(a), close(b)])
  console.log('PASS active, hidden, take-all and closed window shifts ignored, search paused, both later reveals retained')
}

async function race () {
  const pair = await Promise.all([login('C'), login('D')])
  const raids = await Promise.all(pair.map(deploy))
  assert.equal(raids[0], raids[1])
  const trial = await search(pair[0], 'test_meds')
  const samples = cells(pair[0])
  assert(samples.length > 0)
  await shift(pair[0], 0, failure)
  await wait(() => windowOf(pair[0]) && pair[0].currentWindow !== trial, 'trial rejection redraw')
  assert.deepEqual(cells(pair[0]), samples)
  await close(pair[0])
  const pages = await Promise.all(pair.map(bot => search(bot, 'safe')))
  const [[key, offered]] = cells(pair[0])
  assert.deepEqual(cells(pair[1]), [[key, offered]])
  // Both have room for the whole roll and both act on the same revision.
  await Promise.all(pair.map(bot => bot.clickWindow(0, 0, 1)))
  await wait(() => pair.every(bot => !bot.currentWindow), 'race emptied both views')
  pair.forEach((bot, i) => replayShift(bot, pages[i], 0))
  await Promise.all(pair.map(async bot => {
    const from = bot.lines.length
    bot.chat('/cv leave confirm')
    await bot.expect('已放弃本次行动', from)
  }))
  const wins = pair.map(moved)
  assert.equal(wins[0] + wins[1], 1)
  const amounts = pair.map((bot, i) => {
    const p = bot.saved()
    assert(!p.activeRaid && !p.deployment)
    assert.deepEqual(p.loadout, {})
    assert(p.secure.every(item => 'craftov:' + item.id === key && !item.test))
    const amount = p.secure.reduce((sum, item) => sum + item.amount, 0)
    assert.equal(amount, wins[i] * offered)
    return amount
  })
  console.log('PASS trial items refused, two simultaneous clicks, exactly one grant survived surrender', { offered, amounts })
}

async function extract (bot) {
  const mark = bot.lines.length
  const { x, z } = bot.entity.position
  await bot.look(Math.atan2(x - 106.5, z - 8.5), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - 106.5, bot.entity.position.z - 8.5) < 1.2, 'enter extraction')
  } finally { bot.clearControlStates() }
  await bot.expect('撤离成功', mark)
  return bot.saved()
}

async function exercise () {
  const tables = fixtures()
  await start()
  let [a, b] = await Promise.all([login('A'), login('B')])
  const [raid, peer] = await Promise.all([deploy(a), deploy(b)])
  assert.equal(raid, peer)
  const original = [a.saved(), b.saved()]
  a = await personal(a, b, raid)
  const { id, total } = await partial(a, b, tables)
  await progressive(a, b)
  for (const [i, bot] of [a, b].entries()) {
    assert.deepEqual(bot.saved().secure, original[i].secure)
    assert.deepEqual(bot.saved().deployment, original[i].deployment)
  }
  const [owner, other] = await Promise.all([extract(a), extract(b)])
  const units = p => p.secure.filter(item => item.id === id).reduce((sum, item) => sum + item.amount, 0)
  assert.equal(units(owner), 30)
  assert.equal(units(other), total - 1)
  assert.equal(units(owner) - units(original[0]) + units(other), total)
  const rewards = owner.secure.filter(i => i.id === 'master_chip')
  assert.equal(rewards.length, 1)
  assert(rewards[0].uid)
  assert.equal(owner.secure.length, 4)
  assert.equal(other.secure.filter(i => i.id === 'urine_purifier').length, 1)
  assert(!other.secure.some(i => i.id === 'master_chip'))
  assert.equal(owner.luck.jackpots.master_chip, 0)
  assert.equal(owner.luck.quota, 0)
  assert.deepEqual(owner.luck.future, { keep: [null, 7] })
  assert.equal(owner.tasks[0].progress, 2)
  assert.equal(other.tasks[0].progress, 1)
  for (const [i, p] of [owner, other].entries()) {
    assert(!p.activeRaid && !p.deployment)
    assert.deepEqual(p.loadout, original[i].loadout)
    assert.deepEqual(p.stash, [])
    assert.deepEqual(p.mailbox, [])
    const value = i === 0 ? tables.chip + tables.pool[id] : tables.sample + tables.pool[id] * (total - 1)
    assert.equal(p.reports[0].profit, value)
    assert.equal(p.stats.extracted_value, value)
  }
  console.log('PASS two extractions conserved quantities, private UID, quota, first-search tasks and actual profits', owner.reports[0].profit, other.reports[0].profit)
  await race()
  await stop()
  assert.deepEqual(a.saved().secure, owner.secure)
  assert.deepEqual(b.saved().secure, other.secure)
}

for (const sig of ['SIGINT', 'SIGTERM']) process.on(sig, () => { interrupted = Error(sig) })
exercise().catch(error => {
  process.exitCode = 1
  console.error(error, [...online].map(bot => [bot.lines.slice(-8), cells(bot)]), server?.log.slice(-3200))
}).finally(async () => {
  for (const bot of online) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
