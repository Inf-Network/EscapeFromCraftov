// node tools/minestom/loot-test.js after :platform:minestom:installDist. Requires Python 3 and PyYAML.
// Use the bundled proving ground and a fresh account. Only Minestom writes the profile.
const lootWindow = require('./loot-window')
const assert = require('node:assert/strict')
const { execFileSync, spawn } = require('node:child_process')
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
const modelPack = require('./model-pack')(port)
const { text } = modelPack
assert([26182, 26214, 26223, 26953].includes(port))
const username = 'loot' + randomBytes(5).toString('hex')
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
  const child = spawn(launcher, [], {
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

// Check the loot UI's catalog prices separately from the value of the saved instances.
const definitions = JSON.parse(execFileSync('python3', ['-B', '-c',
  'import json, sys, yaml; json.dump(yaml.safe_load(sys.stdin)["items"], sys.stdout)'
], { input: fs.readFileSync(path.join(root, 'src/main/resources/items.yml')), encoding: 'utf8' }))
const icons = records => records.map(({ id, amount }) => ({ model: definitions[id].model || `craftov:${id}`, amount }))
const withoutPrices = items => items.map(({ model, amount }) => ({ model, amount }))

// This scenario leaves the secure container and mailbox untouched. Reprice the two loadouts
// independently so identical mistakes in the report and lifetime statistic cannot pass.
function loadoutValue (saved, actual) {
  const price = id => definitions[id].value ?? 100
  function value (item) {
    const def = definitions[item.id]
    let unit = price(item.id)
    if (!actual) return unit * item.amount
    const max = def.durability ?? def.med?.pool
    if (max > 0 && item.dura != null) {
      const fraction = Math.max(0, Math.min(1, item.dura / max))
      unit *= ['MEDICAL', 'KEY'].includes(def.category) ? Math.max(0.1, fraction) : 0.25 + 0.75 * fraction
    }
    let total = Math.round(unit) * item.amount
    if (item.ammoType && item.ammo > 0) total += price(item.ammoType) * item.ammo
    if (item.optic) total += price(item.optic)
    for (const id of Object.values(item.attach ?? {})) total += price(id)
    for (const child of item.contents ?? []) total += value(child)
    return total
  }
  return Object.values(saved.loadout).reduce((sum, item) => sum + value(item), 0)
}

const model = item => item?.componentMap.get('item_model')?.data
const stashCell = i => 9 + Math.floor(i / 6) * 9 + i % 6

function readItem (item) {
  const id = model(item)
  assert.match(id, /^craftov:/)
  const info = text(item.customLore[0]).match(/数量 (\d+)\s+·\s+单价 ◈([\d,]+)/)
  assert(info, `Missing quantity or price for ${id}`)
  assert.equal(item.count, Number(info[1]))
  return { model: id, amount: item.count, price: Number(info[2].replaceAll(',', '')) }
}

function contents (window, title) {
  assert.equal(text(window.title), title, JSON.stringify(window.title))
  return lootWindow.stacks(window).map(readItem)
}

// A roll can top up an existing stack or split across cells. Compare units by model, not slot count.
function counts (items) {
  const totals = {}
  for (const item of items) totals[item.model] = (totals[item.model] ?? 0) + item.amount
  return totals
}

// Mineflayer creates currentWindow before the server's contents have arrived.
function freshWindow (previous) {
  const window = bot.currentWindow
  return window !== previous && opened.has(window) && window
}

async function open (cmd) {
  assert(!bot.currentWindow)
  bot.chat('/cv ' + cmd)
  return wait(() => freshWindow(null), cmd)
}

async function stash (saved) {
  const window = await open('stash')
  assert.equal(window.inventoryStart, 54)
  const total = loadoutValue({ loadout: saved.stash }, true)
  const unit = total >= 1e8 ? 1e8 : total >= 1e4 ? 1e4 : 1
  const short = Math.round(total * 100 / unit) / 100 + (unit === 1e8 ? '亿' : unit === 1e4 ? '万' : '')
  assert.equal(text(window.title), `仓库 ${saved.stash.length}/${saved.stashCapacity} · ◈${short}`)
  assert.equal(text(window.slots[49].customName), `仓库总价值 ◈${total.toLocaleString('en-US')}`)
  assert(saved.stash.length <= 24, 'expected one page for this fixture')
  const cells = Array.from({ length: 24 }, (_, i) => window.slots[stashCell(i)])
  assert.deepEqual(withoutPrices(cells.filter(Boolean).map(readItem)), icons(saved.stash))
  for (const [slot, index] of [[39, 15], [38, 24], [37, 33], [36, 42]]) {
    const equipped = saved.loadout[slot]
    assert.equal(model(window.slots[index]), equipped && icons([equipped])[0].model)
  }
  return window
}

async function editStash (saved, slot, changed) {
  const page = await stash(saved)
  await bot.clickWindow(slot, 0, 0)
  const next = await wait(() => freshWindow(page), 'stash redraw')
  bot.closeWindow(next)
  await wait(() => changed(profile()), 'one durable stash edit')
  const after = profile()
  assert.deepEqual(counts(icons([...after.stash, ...Object.values(after.loadout)])),
    counts(icons([...saved.stash, ...Object.values(saved.loadout)])), 'stash edit lost or duplicated items')
  assert.deepEqual(after.stats, saved.stats)
  return after
}

async function bag (before) {
  const window = await open('bag')
  const slots = window.slots.slice(0, 40)
  const rig = definitions[before.loadout[37].id].slots
  const pack = definitions[before.loadout[36].id].slots
  const capacity = 7 + rig + pack
  const records = []
  let used = 0
  for (let slot = 0; slot < 40; slot++) {
    const item = slots[slot]
    if (slot === 2) assert.equal(model(item), 'craftov:knife_starter')
    else if (slot === 8) assert.equal(model(item), 'craftov:ui/terminal')
    else if (slot >= 9 + rig && slot < 18) assert.equal(model(item), 'craftov:ui/locked_rig')
    else if (slot >= 18 + pack && slot < 36) assert.equal(model(item), 'craftov:ui/locked_pack')
    else if (item) {
      records.push(readItem(item))
      if (slot < 36) used++
    }
  }
  assert.equal(text(window.title), `行动背包 ${used}/${capacity}`)
  assert(used <= capacity)
  bot.closeWindow(window)
  return { records, free: capacity - used }
}

async function take (dx, title, limit = Infinity) {
  const hit = await wait(() => Object.values(bot.entities).find(e => e.name === 'interaction' &&
    Math.hypot(e.position.x - (8.5 + dx), e.position.y - 65, e.position.z - 13.5) < 0.1), title)
  // Minestom dispatches PlayerEntityInteractEvent for InteractAt only.
  const click = () => bot.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  const from = bot.lines.length
  await click()
  const empty = () => bot.lines.slice(from).some(line => line.includes('箱子已空'))
  await wait(() => lootWindow.revealed(freshWindow(null)) || empty(), `opening ${title}`)
  if (empty()) return []
  const items = contents(bot.currentWindow, title)
  assert(items.length > 0, `Empty menu for ${title}`)
  for (let i = 0; i < items.length; i++) {
    const page = bot.currentWindow
    assert.deepEqual(contents(page, title), items.slice(i), 'remaining crate contents')
    const mark = bot.lines.length
    await bot.clickWindow(0, 0, 0)
    if (i === limit) {
      await message('物资仍在箱内', mark)
      const full = await wait(() => freshWindow(page), 'full bag redraw')
      assert.deepEqual(contents(full, title), items.slice(i), 'full bag consumed a stack')
      bot.closeWindow(full)
      await click()
      const reopened = await wait(() => freshWindow(null), 'reopening full crate')
      assert.deepEqual(contents(reopened, title), items.slice(i), 'reopening rerolled the remainder')
      bot.closeWindow(reopened)
      return items.slice(0, i)
    }
    await message('已放入行动背包，已用', mark)
    if (i + 1 < items.length) await wait(() => freshWindow(page), 'refreshed crate')
    else await wait(() => empty() && !bot.currentWindow, 'empty crate closing')
  }
  assert.equal(limit, Infinity, 'trial supplies must exceed available capacity')
  // The very same interaction entity must stay empty on a second search.
  const again = bot.lines.length
  await click()
  await message('箱子已空', again)
  assert(!bot.currentWindow)
  return items
}

function unchanged (saved, before) {
  for (const field of ['money', 'stash', 'secure', 'mailbox', 'mail', 'claims']) {
    assert.deepEqual(saved[field], before[field], `unexpected change to ${field}`)
  }
}

async function lobby (saved) {
  assert.equal(saved.activeRaid ?? null, null)
  assert.equal(saved.deployment ?? null, null)
  assert.equal(saved.luck.deployed ?? null, null)
  bot.closeWindow(await stash(saved))
  await command('bag', '行动背包为空')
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

async function raid (before, bringHome) {
  // An ordinary crate can legitimately roll no items. Only retry that specific outcome.
  for (let attempt = 1; attempt <= 5; attempt++) {
    const from = bot.lines.length
    await command('queue proving NORMAL', '已加入匹配')
    await message('· proving · 小队 1', from)
    await wait(() => Math.hypot(bot.entity.position.x - 8.5, bot.entity.position.z - 13.5) < 0.2, 'first spawn')
    const active = profile()
    assert(active.activeRaid && active.activeRaid === active.deployment?.raid)
    assert.equal(active.deployment.map, 'proving')
    assert.equal(active.deployment.tier, 'NORMAL')
    assert.deepEqual(active.deployment.loadout, before.loadout)
    assert.equal(active.stats.raids, (before.stats.raids ?? 0) + 1)
    unchanged(active, before)
    assert.deepEqual(active.loadout, before.loadout)
    const original = icons(Object.values(before.loadout))
    const initial = await bag(before)
    assert.deepEqual(counts(initial.records), counts(original))
    assert.equal(initial.free, 8, 'prepared loadout must leave eight open cells')
    const real = await take(2, '杂物箱')
    assert(real.every(item => item.price > 0))
    const loaded = await bag(before)
    assert.deepEqual(counts(loaded.records), counts([...original, ...real]))
    assert(loaded.free > 0 && loaded.free <= initial.free)
    const samples = await take(-2, '测试军械库 · 医疗', loaded.free)
    assert.equal(samples.length, loaded.free)
    assert(samples.every(item => item.price === 0))
    const full = await bag(before)
    assert.equal(full.free, 0)
    assert.deepEqual(counts(full.records), counts([...original, ...real, ...samples]))
    assert.deepEqual(profile(), active, 'unsettled loot reached the profile')
    // Extract even on an empty ordinary roll so a retry keeps the prepared equipment.
    const success = bringHome || real.length === 0
    if (success) await extract()
    else await command('leave confirm', '已放弃本次行动')
    const saved = profile()
    // A valuable random roll can cross several levels. Only the exact level rewards may change cash.
    let xp = before.xp + saved.reports[0].xp
    let level = before.level
    let reward = 0
    while (level < 60 && xp >= Math.round(800 * level ** 1.25)) {
      xp -= Math.round(800 * level ** 1.25)
      reward += 5000 * ++level
    }
    assert.equal(saved.reports[0].levelReward ?? 0, reward)
    // Task grants follow the raid's own level reward and are separate from the report XP.
    for (const [i, task] of saved.tasks.entries()) {
      if (!task.done || before.tasks[i].done) continue
      assert(success && ['EXTRACT', 'EXTRACT_VALUE'].includes(task.kind))
      xp += task.xp
      reward += task.reward
      while (level < 60 && xp >= Math.round(800 * level ** 1.25)) {
        xp -= Math.round(800 * level ** 1.25)
        reward += 5000 * ++level
      }
    }
    assert.equal(saved.level, level)
    assert.equal(saved.xp, xp)
    unchanged(saved, { ...before, money: before.money + reward })
    assert.equal(saved.stats.raids, active.stats.raids)
    assert.equal(saved.stats.extracts ?? 0, (before.stats.extracts ?? 0) + Number(success))
    assert.equal(saved.stats.deaths ?? 0, (before.stats.deaths ?? 0) + Number(!success))
    const listed = real.reduce((total, item) => total + item.amount * item.price, 0)
    if (success) assert.equal(loadoutValue(saved, false) - loadoutValue(before, false), listed)
    const profit = success ? loadoutValue(saved, true) - loadoutValue(before, true) : null
    const value = Math.max(0, profit ?? 0)
    assert.equal(saved.reports[0].profit ?? null, profit)
    assert.equal(saved.reports[0].extractedValue, value)
    assert.equal(saved.stats.extracted_value ?? 0, (before.stats.extracted_value ?? 0) + value)
    assert(!JSON.stringify(saved).includes('"test":true'), 'trial item persisted')
    assert.deepEqual(counts(icons(Object.values(saved.loadout))), success ? counts([...original, ...real]) : {})
    if (success) {
      const ids = new Set()
      for (const slot of [0, 1, 36, 37, 38, 39]) {
        const original = before.loadout[slot]
        const kept = saved.loadout[slot]
        if (original && original.uid == null && (definitions[original.id].stack ?? 1) === 1) {
          // RaidOwnership.begin tags previously unnumbered single items on the detached bag.
          assert.match(kept.uid, /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/)
          assert.deepEqual(kept, { ...original, uid: kept.uid })
        } else assert.deepEqual(kept, original)
        if (kept?.uid) {
          assert(!ids.has(kept.uid), 'duplicate equipment identity')
          ids.add(kept.uid)
        }
      }
    }
    await lobby(saved)
    if (real.length) {
      console.log('PASS', success ? 'extract' : 'abandon', { ordinary: real.length, trial: samples.length, value })
      return saved
    }
    console.log('Empty random crate, retrying in a fresh raid')
    before = saved
  }
  throw Error('No ordinary items after five raids')
}

async function run () {
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'craftov-loot-'))
  console.log('Isolated Minestom', cwd, username)
  await start()
  let first = profile()
  assert.equal(first.stash.length, 9)
  assert.equal(Object.keys(first.loadout).length, 10)
  assert.deepEqual(first.mailbox, [])
  await lobby(first)
  // Fill the three spare pockets so nine distinct loaner stacks cannot all fit.
  for (const id of ['splint', 'hemostat', 'frag']) {
    const index = first.stash.findIndex(record => record.id === id)
    assert(index >= 0)
    first = await editStash(first, stashCell(index), p => p.stash.length === first.stash.length - 1)
  }
  console.log('PASS starter stash, equipment and three durable withdrawals')
  let extracted = await raid(first, true)
  await stop()
  await start()
  assert.deepEqual(profile(), extracted, 'restart changed extracted equipment')
  // Deposit newly occupied cells once through the lower half of the real stash window.
  for (let i = 11; i < 36; i++) {
    if (extracted.loadout[i]) extracted = await editStash(extracted, 54 + i - 9, p => !p.loadout[i])
  }
  const abandoned = await raid(extracted, false)
  await stop()
  assert.deepEqual(profile(), abandoned, 'shutdown changed settled loot')
  await start()
  assert.deepEqual(profile(), abandoned, 'restart changed loot or duplicated starter supplies')
  await lobby(abandoned)
  await stop()
  assert.deepEqual(profile(), abandoned)
  console.log('PASS persisted stash, loadout, mailbox, statistics and cleared raid markers after restart')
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
