// node tools/minestom/cargo-test.js after :platform:minestom:installDist.
// Use the bundled proving ground and a fresh account. Only Minestom writes the profile.
const lootWindow = require('./loot-window')
const assert = require('node:assert/strict')
const { spawn, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const os = require('node:os')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const port = Number(process.env.PORT || 26182)
assert([26182, 26952].includes(port))
const roll = process.argv[2] || 'random'
assert(process.argv.length <= 3 && ['random', 'bandage', 'other', 'empty'].includes(roll), 'Expected random, bandage, other or empty')
const fixed = roll !== 'random'
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib')

// Only the temporary host sees this loot table. Trial supplies, stacking and values
// always come from the same installation as the default random regression.
function fixture () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  return JSON.parse(execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import json, sys, yaml, zipfile
with zipfile.ZipFile(sys.argv[1]) as jar:
    items = yaml.safe_load(jar.read('content/items.yml'))['items']
    loot = yaml.safe_load(jar.read('content/loot.yml'))
print(json.dumps([[key, item.get('model',key), item.get('name',key)] for key,item in items.items()]))
mode = sys.argv[2]
if mode == 'random': sys.exit(0)
count = 0 if mode == 'empty' else 1
loot['containers']['crate'].update(items=[count, count], categories={'MEDICAL': 1},
                                 rarity={'BLUE' if mode == 'other' else 'WHITE': 1})
folder = Path('fixture/content')
folder.mkdir(parents=True)
(folder / 'loot.yml').write_text(yaml.safe_dump(loot, allow_unicode=True, sort_keys=False))
`, path.join(lib, 'minestom.jar'), roll], { cwd, encoding: 'utf8' }))
}
const modelPack = require('./model-pack')(port)
const { text } = modelPack
const username = 'cargo' + randomBytes(5).toString('hex')
const opened = new WeakSet()
let cwd, server, bot, uuid, interrupted

async function wait (check, what, timeout = 12000) {
  const until = Date.now() + timeout
  while (true) {
    if (interrupted) throw interrupted
    if (server.error) throw server.error
    if (!server.stopping) {
      if (server.closed || server.child.exitCode != null || server.child.signalCode != null) throw Error('Minestom exited')
      if (bot?.failure) throw bot.failure
    }
    const result = check()
    if (result) return result
    if (Date.now() >= until) throw Error(`Timeout waiting for ${what}`)
    await sleep(35)
  }
}

async function start () {
  assert(!server || server.closed)
  bot = null
  const launch = fixed ? ['java', ['-Djava.awt.headless=true', '-cp',
    path.join(cwd, 'fixture') + path.delimiter + path.join(lib, '*'),
    'net.infnetwork.snowball.craftov.minestom.Server']] : [launcher, []]
  const child = spawn(...launch, {
    cwd,
    env: {
      PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
      ...modelPack.env,
      ...require('./spawn-fixture'), CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '5'
    }
  })
  const current = { child, stdout: '', log: '' }
  server = current
  child.on('error', error => { current.error = error })
  child.stdin.on('error', error => { current.error = error })
  child.once('close', () => { current.closed = true })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => {
      current.log = (current.log + text).slice(-6000)
      if (stream === child.stdout) current.stdout += text
    })
  }
  // A port collision must fail before the bot attempts to connect.
  await wait(() => current.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`)), 'own server', 45000)
  await connect()
}

async function connect () {
  const session = mineflayer.createBot({ host: '127.0.0.1', port, username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
  const modelsReady = modelPack.attach(session)
  bot = session
  session.lines = []
  session.on('messagestr', (line, type) => { if (type !== 'game_info') session.lines.push(line) })
  session.on('windowOpen', window => opened.add(window))
  session.on('error', error => { session.failure = error })
  session.on('kicked', reason => { session.failure = Error(`Kicked: ${JSON.stringify(reason)}`) })
  session.once('end', () => {
    session.ended = true
    session.failure ??= Error('Unexpected disconnect')
  })
  await message('独立测试档案', 0)
  await wait(modelsReady, 'Craftov pack and inventory projection')
  uuid ??= bot._client.uuid
  assert.match(uuid, /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i)
  assert.equal(bot._client.uuid, uuid)
}

async function stop () {
  if (bot.failure) throw bot.failure
  server.stopping = true
  // Let the client close the lobby connection before the server shuts down its sockets.
  bot.quit()
  await wait(() => bot.ended, 'bot logout')
  server.child.stdin.write('stop\n')
  await wait(() => server.closed, 'clean shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
}

function message (text, from) {
  return wait(() => bot.lines.slice(from).some(line => line.includes(text)), text, 30000)
}

function command (cmd, text) {
  const from = bot.lines.length
  bot.chat('/cv ' + cmd)
  return message(text, from)
}

function profile () {
  const file = path.join(cwd, 'minestom-data', 'players', uuid + '.json')
  const saved = JSON.parse(fs.readFileSync(file, 'utf8'))
  assert.equal(saved.uuid, uuid)
  assert.equal(saved.name, username)
  assert.equal(saved.receivedStarter, true)
  return saved
}

async function extract () {
  const from = bot.lines.length
  const { x, z } = bot.entity.position
  await bot.look(Math.atan2(x - 8.5, z - 8.5), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - 8.5, bot.entity.position.z - 8.5) < 1.2, 'walking into extraction')
  } finally {
    bot.clearControlStates()
  }
  await message('撤离成功', from)
}

const model = item => item?.componentMap.get('item_model')?.data
const inv = slot => model(bot.inventory.slots[slot])

async function panel (cmd, name) {
  const old = bot.currentWindow
  bot.chat('/cv ' + cmd)
  return await windowAfter(old, name)
}

async function windowAfter (old, name) {
  const page = await wait(() => bot.currentWindow !== old && opened.has(bot.currentWindow) && bot.currentWindow, name)
  assert(text(page.title).startsWith(name), text(page.title))
  return page
}

async function click (slot, title, button = 0) {
  const old = bot.currentWindow
  await bot.clickWindow(slot, button, 0)
  return windowAfter(old, title)
}

async function close () {
  bot.closeWindow(bot.currentWindow)
  await sleep(140)
}

async function deploy () {
  const from = bot.lines.length
  await command('queue proving NORMAL', '已加入匹配')
  await message('· proving · 小队 1', from)
  await wait(() => Math.hypot(bot.entity.position.x - 8.5, bot.entity.position.z - 13.5) < 0.2, 'spawn')
  assert(profile().activeRaid)
}

async function search (dx, title) {
  const hit = await wait(() => Object.values(bot.entities).find(e => e.name === 'interaction' &&
    Math.hypot(e.position.x - (8.5 + dx), e.position.y - 65, e.position.z - 13.5) < 0.1), title)
  const from = bot.lines.length
  bot.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  await wait(() => (opened.has(bot.currentWindow) && lootWindow.revealed(bot.currentWindow)) || bot.lines.slice(from).some(line => line.includes('箱子已空')), title)
  if (!bot.currentWindow) return null
  assert(text(bot.currentWindow.title).startsWith(title))
  return bot.currentWindow
}

async function supplies () {
  const page = await panel('stash', '仓库 9/120')
  assert.equal(page.inventoryStart, 54)
  assert.equal(model(page.slots[33]), 'craftov:rig_1')
  assert.equal(model(page.slots[42]), 'craftov:pack_1')
  assert.equal(page.slots[25].count, 3)
  assert.equal(text(page.slots[25].customName), '切换为三行 · 紧凑')
  assert.equal(model(page.slots[54 + 27 + 2]), 'craftov:knife_starter')
  const packed = await click(33, '仓库 12/120')
  assert.equal(model(packed.slots[21]), 'craftov:rig_1')
  await wait(() => profile().stash.at(-1)?.contents?.length === 2, 'packed contents')
  assert.equal(profile().loadout['9'], undefined)
  assert.equal(model(packed.slots[54]), 'craftov:ui/locked_rig')
  await click(21, '仓库 9/120')
  await wait(() => profile().loadout['9']?.amount === 60, 'unpacked rig')
  assert.equal(profile().loadout['37'].contents, undefined)
  await close()
  const before = profile()
  assert.equal(inv(38), 'craftov:knife_starter')
  assert.equal(inv(44), 'craftov:ui/terminal')
  assert.equal(inv(7), 'craftov:rig_1')
  assert.equal(inv(8), 'craftov:pack_1')
  assert.equal(inv(13), 'craftov:ui/locked_rig')
  assert.equal(inv(24), 'craftov:ui/locked_pack')
  assert.equal(inv(40), 'craftov:medkit_s')
  assert.equal(before.loadout['2'], undefined)
  assert.equal(before.loadout['8'], undefined)
  const start = bot.lines.length
  await bot.clickWindow(39, 0, 0)
  await message('已选中', start)
  await bot.clickWindow(43, 0, 0)
  await wait(() => profile().loadout['7']?.amount === 2 && inv(43) === 'craftov:bandage', 'move pocket')
  assert(!profile().loadout['3'])
  assert(!bot.inventory.selectedItem)
  console.log('PASS equipment projection, packed rig round trip, protected slots and pocket movement')
}

function amounts (profile) {
  const totals = new Map()
  function add (item) {
    if (!item) return
    assert(Number.isSafeInteger(item.amount) && item.amount > 0)
    totals.set(item.id, (totals.get(item.id) ?? 0) + item.amount)
    for (const child of item.contents ?? []) add(child)
  }
  for (const store of [Object.values(profile.loadout), profile.stash, profile.secure, profile.mailbox ?? []]) {
    for (const item of store) add(item)
  }
  return totals
}

async function run () {
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'craftov-cargo-'))
  console.log('Isolated Minestom', port, cwd, username)
  const catalog = fixture()
  await start()
  await supplies()
  const moved = profile()
  await stop()
  await start()
  assert.deepEqual(profile(), moved)
  await deploy()
  const active = profile()
  assert.deepEqual(active.deployment.loadout, moved.loadout)
  const test = await search(-2, '测试军械库')
  assert(test)
  assert.equal(model(test.slots[0]), 'craftov:bandage')
  assert.equal(test.slots[0].count, 1)
  await click(0, '测试军械库')
  await close()
  const ordinary = await search(2, '杂物箱')
  // Snapshot before clickWindow changes the predicted stack on the client.
  const picked = ordinary ? { model: model(ordinary.slots[0]), amount: ordinary.slots[0].count } : null
  if (roll === 'bandage') assert.deepEqual(picked, { model: 'craftov:bandage', amount: 1 })
  if (roll === 'other') assert(picked && picked.model !== 'craftov:bandage' && picked.amount === 1)
  if (roll === 'empty') assert.equal(picked, null)
  const extra = picked?.model === 'craftov:bandage' ? picked.amount : 0
  const departure = moved.loadout['7']
  assert.equal(departure.id, 'bandage')
  assert.equal(departure.amount, 2)
  const expected = amounts(moved)
  if (ordinary) {
    const name = text(ordinary.slots[0].componentMap.get('custom_name')?.data)
    // Several keys share a model. Resolve the actual record by its display name as well.
    const matches = catalog.filter(([, key, label]) => name === label &&
      (key.includes(':') ? key : `craftov:${key}`) === picked.model)
    assert.equal(matches.length, 1, `Ambiguous loot ${name} ${picked.model}`)
    const id = matches[0][0]
    expected.set(id, (expected.get(id) ?? 0) + picked.amount)
    const from = bot.lines.length
    await bot.clickWindow(0, 0, 0)
    await message('已放入行动背包', from)
    if (bot.currentWindow) await close()
  }
  const bag = await panel('bag', '行动背包')
  const shape = page => page.slots.slice(0, 40).map(stack => stack && [model(stack), stack.count])
  const layout = shape(bag)
  assert.deepEqual(layout[3], ['craftov:bandage', 1], 'trial item stays in its own slot')
  assert.deepEqual(layout[7], ['craftov:bandage', departure.amount + extra], 'only real loot merges into the departure stack')
  console.log('ROLL', roll, picked, 'trial', layout[3], 'pocket', layout[7])
  await close()
  assert.deepEqual(profile(), active, 'unsettled cargo persisted')
  const prior = bot
  prior.quit()
  await new Promise(resolve => prior.once('end', resolve))
  await sleep(220)
  await connect()
  await message('· proving · 小队 1', 0)
  const resumed = await panel('bag', '行动背包')
  assert.deepEqual(shape(resumed), layout)
  await close()
  await extract()
  const kept = profile()
  assert(!kept.activeRaid && !kept.deployment)
  assert(!JSON.stringify(kept).includes('"test":true'))
  assert.deepEqual(kept.loadout['7'], { ...departure, amount: departure.amount + extra })
  assert.equal(kept.loadout['3'], undefined, 'trial slot must be empty on extraction')
  assert.deepEqual(amounts(kept), expected, 'only the exact ordinary pickup may survive extraction')
  if (roll === 'bandage') assert.equal(kept.stats.extracted_value, 800)
  if (roll === 'empty') assert.equal(kept.stats.extracted_value ?? 0, 0)
  assert.equal(kept.loadout['0'].uid, moved.loadout['0'].uid)
  if (ordinary) assert(kept.stats.extracted_value > 0)
  console.log('PASS live reconnect, extraction, persistent equipment and trial removal')

  // Pack both carriers into the stash. Only the remaining open pockets can take supplies.
  await panel('stash', '仓库')
  await click(33, '仓库')
  await click(42, '仓库')
  await close()
  await wait(() => !profile().loadout['37'] && !profile().loadout['36'], 'packed carriers')
  const packed = profile()
  await deploy()
  await search(-2, '测试军械库')
  let full = false
  for (let i = 0; i < 6; i++) {
    const old = bot.currentWindow
    const line = bot.lines.length
    const before = old.slots.slice(0, old.inventoryStart).map(model)
    const next = await click(0, '测试军械库')
    if (bot.lines.slice(line).some(s => s.includes('物资仍在箱内'))) {
      assert.deepEqual(next.slots.slice(0, next.inventoryStart).map(model), before)
      full = true
      break
    }
  }
  assert(full)
  await close()
  const safe = await panel('secure', '安全箱')
  const mark = bot.lines.length
  const trialSlot = safe.inventoryStart + 27 + 3
  const trialModel = model(safe.slots[trialSlot])
  assert(trialModel)
  await bot.clickWindow(trialSlot, 0, 0)
  await message('安全箱空间不足或无法存入此物品', mark)
  await wait(() => model(safe.slots[trialSlot]) === trialModel && !safe.selectedItem, 'rejected trial restored')
  assert.equal(safe.slots[0], null)
  assert.equal(bot.currentWindow, safe)
  const protectedPage = await click(safe.inventoryStart + 27 + 4, '安全箱 1/3')
  assert.equal(model(protectedPage.slots[0]), 'craftov:medkit_s')
  await close()
  await command('leave confirm', '已放弃本次行动')
  const lost = profile()
  assert.deepEqual(lost.loadout, {})
  assert.deepEqual(lost.stash, packed.stash)
  assert.deepEqual(lost.secure, [packed.loadout['4']])
  assert(!JSON.stringify(lost).includes('"test":true'))
  assert.equal(lost.stats.deaths, 1)
  console.log('PASS full bag preserves shared loot, trial items refused, surrender retains secure contents')
  await stop()
  await start()
  assert.deepEqual(profile(), lost)
  await stop()
  console.log('PASS clean restart after settlement')
}

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => { interrupted = Error(signal) })
}

run().catch(error => {
  process.exitCode = 1
  console.error(error, bot?.lines, server?.log)
}).finally(async () => {
  if (bot && !bot.ended) bot.quit()
  if (server && !server.closed) {
    const { child } = server
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
