// node tools/minestom/loot-test.js after :platform:minestom:installDist.
// Use the bundled proving ground and a fresh account. Only Minestom writes the profile.
const assert = require('node:assert/strict')
const { spawn } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const os = require('node:os')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const port = 26147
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
      CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '5'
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
  await wait(() => /^Done \(.*\)! Craftov .* 127\.0\.0\.1:26147 maps=/m.test(current.stdout), 'own server', 45000)
  const session = mineflayer.createBot({ host: '127.0.0.1', port, username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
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

function text (n) {
  if (typeof n === 'string') return n
  if (!n) return ''
  if (Array.isArray(n)) return n.map(text).join('')
  if (typeof n.type === 'string' && 'value' in n) return text(n.value)
  return text(n.text) + text(n['']) + text(n.extra)
}

// Several keys have distinct IDs but share an icon. Resolve those aliases from the item table.
const definitions = fs.readFileSync(path.join(root, 'src/main/resources/items.yml'), 'utf8')
const aliases = new Map([...definitions.matchAll(/^  (\w+): .*?model: "([^"]+)"/gm)].map(([, id, model]) => [id, model]))
const icons = records => records.map(({ id, amount }) => ({ model: aliases.get(id) || `craftov:${id}`, amount }))
const withoutPrices = items => items.map(({ model, amount }) => ({ model, amount }))

function contents (window, title) {
  assert.equal(text(window.title), title, JSON.stringify(window.title))
  return window.slots.slice(0, window.inventoryStart).filter(Boolean).map(item => {
    const model = item.componentMap.get('item_model')?.data
    assert.match(model, /^craftov:/)
    const info = text(item.customLore[0]).match(/数量 (\d+)\s+·\s+单价 ◈([\d,]+)/)
    assert(info, `Missing quantity or price for ${model}`)
    assert.equal(item.count, Number(info[1]))
    return { model, amount: item.count, price: Number(info[2].replaceAll(',', '')) }
  })
}

// Mineflayer creates currentWindow before the server's contents have arrived.
function freshWindow (previous) {
  const window = bot.currentWindow
  return window !== previous && opened.has(window) && window
}

async function preview (cmd, title) {
  assert(!bot.currentWindow)
  bot.chat('/cv ' + cmd)
  const window = await wait(() => freshWindow(null), title)
  const items = contents(window, title)
  bot.closeWindow(window)
  return items
}

async function takeAll (dx, title, alreadyTaken) {
  const hit = await wait(() => Object.values(bot.entities).find(e => e.name === 'interaction' &&
    Math.hypot(e.position.x - (8.5 + dx), e.position.y - 65, e.position.z - 13.5) < 0.1), title)
  // Minestom dispatches PlayerEntityInteractEvent for InteractAt only.
  const click = () => bot.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  const from = bot.lines.length
  await click()
  const empty = () => bot.lines.slice(from).some(line => line.includes('箱子已空'))
  await wait(() => freshWindow(null) || empty(), `opening ${title}`)
  if (empty()) return []
  const items = contents(bot.currentWindow, title)
  assert(items.length > 0, `Empty menu for ${title}`)
  for (let i = 0; i < items.length; i++) {
    const page = bot.currentWindow
    assert.deepEqual(contents(page, title), items.slice(i), 'remaining crate contents')
    const mark = bot.lines.length
    await bot.clickWindow(0, 0, 0)
    await message(`已放入行动背包，共 ${alreadyTaken + i + 1} 组物资`, mark)
    if (i + 1 < items.length) await wait(() => freshWindow(page), 'refreshed crate')
    else await wait(() => empty() && !bot.currentWindow, 'empty crate closing')
  }
  // The very same interaction entity must stay empty on a second search.
  const again = bot.lines.length
  await click()
  await message('箱子已空', again)
  assert(!bot.currentWindow)
  return items
}

function unchanged (saved, before) {
  for (const field of ['money', 'loadout', 'secure', 'mailbox', 'mail', 'claims']) {
    assert.deepEqual(saved[field], before[field], `unexpected change to ${field}`)
  }
}

async function lobby (saved) {
  assert.equal(saved.activeRaid ?? null, null)
  assert.equal(saved.deployment ?? null, null)
  assert.equal(saved.luck.deployed ?? null, null)
  assert.deepEqual(withoutPrices(await preview('stash', '仓库')), icons(saved.stash))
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
    assert.deepEqual(active.stash, before.stash)
    await command('bag', '行动背包为空')
    const real = await takeAll(2, '杂物箱', 0)
    const samples = await takeAll(-2, '测试军械库 · 医疗', real.length)
    assert(samples.length > 0, 'missing test supplies')
    assert.deepEqual(await preview('bag', '行动背包'), [...real, ...samples])
    assert.deepEqual(profile(), active, 'unsettled loot reached the profile')
    const success = bringHome && real.length > 0
    if (success) await extract()
    else await command('leave', '已放弃本次行动')
    const saved = profile()
    unchanged(saved, before)
    assert.equal(saved.stats.raids, active.stats.raids)
    assert.equal(saved.stats.extracts ?? 0, (before.stats.extracts ?? 0) + Number(success))
    const kept = success ? real : []
    const value = kept.reduce((total, item) => total + item.amount * item.price, 0)
    assert.equal(saved.stats.extracted_value ?? 0, (before.stats.extracted_value ?? 0) + value)
    assert.deepEqual(saved.stash.slice(0, before.stash.length), before.stash)
    const added = saved.stash.slice(before.stash.length)
    assert(!added.some(item => item.test))
    assert.deepEqual(icons(added), withoutPrices(kept), 'only ordinary extracted loot may enter the stash')
    await lobby(saved)
    if (real.length) {
      console.log('PASS', success ? 'extract' : 'abandon', { ordinary: real.length, trial: samples.length, added: added.length, value })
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
  const first = profile()
  assert.equal(first.stash.length, 9)
  assert.equal(Object.keys(first.loadout).length, 10)
  assert.deepEqual(first.mailbox, [])
  await lobby(first)
  console.log('PASS starter stash, loadout and empty mailbox')
  const extracted = await raid(first, true)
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
