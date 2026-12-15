// Private 1.21.11 condition pages, quick selection and refresh lifetime.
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
const port = process.argv.includes('--short') ? 27144 : 26421
const prefix = 'cond' + randomBytes(4).toString('hex')
const clients = new Set()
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
async function start () {
  assert.deepEqual(listener(), [])
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    CRAFTOV_PACK_URL: packURL, CRAFTOV_PACK_SHA1: sha1, ...require('./spawn-fixture'), CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: 'content', CRAFTOV_PACK_COMPACT_V1_SHA1: sha1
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

async function login (suffix) {
  assert.deepEqual(listener(), [`p${server.child.pid}`, `n127.0.0.1:${port}`])
  const username = prefix + suffix
  const logMark = server.log.length
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  bot.lines = []
  bot.pages = []
  bot.clears = 0
  bot._client.on('clear_dialog', () => { bot.clears++ })
  bot._client.on('show_dialog', p => bot.pages.push(fromBot('prismarine-nbt').simplify(p.dialog.data)))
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
    const mark = bot.lines.length
    bot.chat(cmd)
    return bot.expect(text, mark)
  }
  await bot.expect('独立测试档案')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  await wait(() => bot.pack, 'pack offer')
  assert.equal(bot.pack.url, packURL)
  assert.equal(bot.pack.hash, sha1)
  bot.packed = suffix === 'a'
  for (const result of bot.packed ? [3, 4, 0] : [1]) bot.reply(result)
  await wait(() => server.log.slice(logMark).includes(`player=${username} status=${bot.packed ? 'SUCCESSFULLY_LOADED' : 'DECLINED'}`), 'pack result')
  return bot
}

const model = stack => stack?.componentMap.get('item_model')?.data

function seed (suffix) {
  const name = prefix + suffix
  const uuid = nameToMcOfflineUUID(name)
  const loadout = { 3: { id: 'bandage', amount: 2 }, 4: { id: 'painkiller', amount: 2 },
    9: { id: 'medkit_s', amount: 1, dura: 77, uid: uuid }, 18: { id: 'splint', amount: 2 },
    36: { id: 'pack_1', amount: 1 }, 37: { id: 'rig_1', amount: 1 } }
  const record = { uuid, name, level: 5, money: 100000, receivedStarter: true, briefed: true, tutorialDone: true,
    loadout, secure: [{ id: 'adrenaline', amount: 1 }] }
  const file = path.join(cwd, 'minestom-data/players', uuid + '.json')
  fs.writeFileSync(file, JSON.stringify(record), { flag: 'wx' })
  return () => JSON.parse(fs.readFileSync(file, 'utf8'))
}

async function page (bot, cmd, title) {
  const start = bot.pages.length
  bot.chat(cmd)
  return wait(() => bot.pages.slice(start).find(p => p.title.text === title), title)
}

function button (dialog, label) {
  const action = dialog.actions.find(a => a.label === label)
  assert(action, JSON.stringify(dialog.actions))
  return action.action.command
}

async function details (bot) {
  const home = await page(bot, '/cv', '行动终端')
  let command
  if (bot.packed) {
    const glyph = require('../../src/main/resources/ui/compact_raid.json').tiles.health.normal
    const panel = Array.isArray(home.body) ? home.body[0] : home.body
    const tile = panel.contents.extra.find(entry => entry.text === glyph)
    assert.equal(tile.click_event.action, 'run_command')
    command = tile.click_event.command
  } else command = button(home, '生命状态')
  const view = await page(bot, command, '伤势详情')
  const rows = [view.body].flat()
  assert.equal(rows.length, 1)
  assert.equal(rows[0].width, 288)
  assert(view.columns * 92 + (view.columns - 1) * 10 <= 300)
  assert(!JSON.stringify(view).includes('craftov:'))
  return view
}

// Search uses the interaction entity directly, without a /cv command that would close the dialog.
async function searchReplacement (bot) {
  const { x, z } = bot.entity.position
  if (z < 11) {
    await bot.look(Math.atan2(x - 8.5, z - 13.5), 0, true)
    bot.setControlState('forward', true)
    try { await wait(() => bot.entity.position.z > 12, 'reach the sample crate') } finally { bot.clearControlStates() }
    await sleep(400)
  }
  const hit = await wait(() => Object.values(bot.entities).find(e => e.name === 'interaction' &&
    Math.hypot(e.position.x - 6.5, e.position.y - 65, e.position.z - 13.5) < 0.1), 'sample crate')
  const target = hit.position.offset(0, 0.25, 0)
  await bot.lookAt(target, true)
  async function replace () {
    const old = await details(bot)
    const start = performance.now()
    await bot.activateEntityAt(hit, target)
    const chest = await wait(() => bot.currentWindow?.slots[0] && bot.currentWindow, 'direct search')
    assert(JSON.stringify(chest.title).includes('测试军械库'))
    return { old, start, chest }
  }
  const quick = await replace()
  bot.closeWindow(quick.chest)
  const elapsed = performance.now() - quick.start
  assert(elapsed < 750, `search must fit between refreshes: ${elapsed} ms`)
  await sleep(1450)
  assert(bot.pages.at(-1) === quick.old, 'timer reopened the hidden condition page')
  bot.chat(button(quick.old, '快捷4 绷带'))
  await sleep(350)
  assert.equal(bot.quickBarSlot, 4, 'old selection survived a short search')

  // Let the timer see the open inventory, then replay only after the inventory is gone.
  const held = await replace()
  await sleep(1250)
  assert.equal(bot.currentWindow, held.chest)
  bot.closeWindow(held.chest)
  bot.chat(button(held.old, '刷新状态'))
  bot.chat(held.old.exit_action.action.command)
  await sleep(400)
  assert(bot.pages.at(-1) === held.old, 'old refresh or return survived closing search')

  const active = await replace()
  const clears = bot.clears
  bot.chat(button(active.old, '快捷4 绷带'))
  await sleep(300)
  assert.equal(bot.currentWindow, active.chest)
  assert.equal(bot.clears, clears, 'old token sent a dialog close over the new window')
  bot.closeWindow(active.chest)
  const fresh = await details(bot)
  bot.chat(button(active.old, '刷新状态'))
  bot.chat(button(held.old, '快捷4 绷带'))
  await sleep(1300)
  assert.equal(button(bot.pages.at(-1), '刷新状态'), button(fresh, '刷新状态'))
  await page(bot, fresh.exit_action.action.command, '行动终端')
  assert.equal(bot.quickBarSlot, 4)
  console.log('PASS direct search replaces old controls permanently, new window and page stay usable', Math.round(elapsed), 'ms')
}

async function run () {
  cwd = fs.mkdtempSync(path.join(root, 'build/condition-actions-'))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  const saved = seed('a')
  seed('b')
  await start()
  const [a, b] = await Promise.all(['a', 'b'].map(login))
  await Promise.all([a, b].map(bot => bot.ask('/cv queue proving NORMAL', '行动 #')))
  assert(saved().activeRaid)
  const [first, plain] = await Promise.all([a, b].map(details))
  assert.deepEqual(first.actions.map(x => x.label), ['快捷4 绷带', '快捷5 止痛药', '胸挂1 急救包', '刷新状态', '下一页'])
  assert.deepEqual(plain.actions.map(x => x.label), first.actions.map(x => x.label))
  assert(JSON.stringify(plain.actions).includes('余量 77'))
  const old = button(first, '胸挂1 急救包')
  const again = await page(a, button(first, '刷新状态'), '伤势详情')
  assert.notEqual(button(again, '胸挂1 急救包'), old)
  a.chat(old)
  b.chat(old)
  b.chat(button(again, '胸挂1 急救包'))
  await sleep(1200)
  assert.equal(a.pages.at(-1), again)
  assert.equal(b.pages.at(-1), plain)
  assert.equal(a.quickBarSlot, 0)
  assert.equal(b.quickBarSlot, 0)
  const lastPlain = await page(b, button(plain, '下一页'), '伤势详情')
  assert.deepEqual(lastPlain.actions.map(x => x.label), ['背包1 夹板', '上一页', '刷新状态'])
  b.chat(button(plain, '胸挂1 急救包'))
  await b.ask(button(lastPlain, '背包1 夹板'), '已选中「夹板」')
  await wait(() => b.quickBarSlot === 5 && !b.inventory.slots[18], 'pack to pocket')
  assert.equal(model(b.inventory.slots[41]), 'minecraft:red_dye')
  assert.equal(b.inventory.slots[41].count, 2)
  const choice = button(again, '胸挂1 急救包')
  a.chat(choice)
  a.chat(choice)
  await wait(() => a.quickBarSlot === 5 && !a.inventory.slots[9], 'rig to pocket')
  assert.equal(model(a.inventory.slots[41]), 'craftov:medkit_s')
  assert.equal(model(a.inventory.slots[18]), 'craftov:splint')
  assert.equal(a.lines.filter(s => s.includes('已选中「急救包」')).length, 1)
  console.log('PASS both pack states, private controls, duplicate selection and two carry regions')

  const select = button(await details(a), '快捷5 止痛药')
  await a.ask(select, '已选中「止痛药」')
  await wait(() => a.quickBarSlot === 4, 'selected pocket')
  await sleep(2100)
  assert.equal(a.inventory.slots[40].count, 2)
  assert(!a.lines.some(s => s.includes('已使用')))
  await a.ask('/cv vitals', '生命 100/100 · 正常')
  // A separate, deliberate game input starts the timer that exercises live redraw.
  a.activateItem()
  await a.expect('已使用止痛药')
  a.deactivateItem()
  const timed = await details(a)
  const seconds = view => Number(JSON.stringify(view.body).match(/止痛 · 剩余 (\d+) 秒/)?.[1])
  assert(seconds(timed) > 0)
  await wait(() => seconds(a.pages.at(-1)) < seconds(timed), 'automatic countdown')
  assert.equal(button(timed, '快捷4 绷带'), button(a.pages.at(-1), '快捷4 绷带'))
  const home = await page(a, timed.exit_action.action.command, '行动终端')
  a.chat(button(timed, '快捷4 绷带'))
  await sleep(1500)
  assert.equal(a.pages.at(-1), home)
  assert.equal(a.quickBarSlot, 4)
  const replaced = await details(a)
  a.chat('/cv bag')
  await wait(() => a.currentWindow, 'bag')
  const bag = a.currentWindow
  a.chat(button(replaced, '快捷4 绷带'))
  await sleep(1400)
  assert.equal(a.currentWindow, bag)
  assert.equal(a.pages.at(-1), replaced)
  a.closeWindow(bag)
  await details(a)
  await a.ask('/cv vitals', '生命 100/100 · 正常')
  const count = a.pages.length
  await sleep(1400)
  assert.equal(a.pages.length, count)
  console.log('PASS selection alone consumes nothing, live refresh, return, bag and command take priority')

  await searchReplacement(a)
  const last = await details(a)
  const { x, z } = a.entity.position
  await a.look(Math.atan2(x - 8.5, z - 8.5), 0, true)
  a.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(a.entity.position.x - 8.5, a.entity.position.z - 8.5) < 1.2, 'exit')
  } finally { a.clearControlStates() }
  await a.expect('撤离成功')
  await wait(() => !saved().activeRaid && a.pages.at(-1).title.text === '行动结算', 'receipt')
  const receipt = a.pages.at(-1)
  a.chat(button(last, '刷新状态'))
  await sleep(1400)
  assert.equal(a.pages.at(-1), receipt)
  const p = saved()
  assert.deepEqual(p.loadout[5], { id: 'medkit_s', amount: 1, dura: 77, uid: a._client.uuid })
  assert(!p.loadout[9])
  assert.equal(p.loadout[3].amount, 2)
  assert.equal(p.loadout[4].amount, 1)
  assert.equal(p.secure[0].id, 'adrenaline')
  console.log('PASS settlement wins, carried slot and exact quantities persisted')

  const beforeDisconnect = await page(b, button(await details(b), '下一页'), '伤势详情')
  b.quit()
  await wait(() => !clients.has(b), 'disconnect with condition visible')
  await sleep(300)
  const back = await login('b')
  await back.expect('行动 #')
  const resumed = await page(back, button(await details(back), '下一页'), '伤势详情')
  back.chat(button(beforeDisconnect, '胸挂1 急救包'))
  back.chat(button(beforeDisconnect, '刷新状态'))
  await sleep(1500)
  assert.equal(back.pages.at(-1), resumed)
  assert.equal(back.inventory.slots[9].count, 1)
  await back.ask(button(resumed, '胸挂1 急救包'), '已选中「急救包」')
  await wait(() => !back.inventory.slots[9] && back.quickBarSlot === 6, 'selection on replacement connection')
  await back.ask('/cv leave confirm', '已放弃')
  console.log('PASS old controls cannot act on the replacement connection')
  await stop()
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => [bot.username, bot.pages.at(-1)?.title, bot.lines.slice(-3), bot.failure]), server?.log.slice(-1200))
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
