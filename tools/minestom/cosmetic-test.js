// node tools/minestom/cosmetic-test.js after installDist and export_maps.py. Only the spawned host is used.
const assert = require('node:assert/strict')
const { spawn, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib/*')
const port = 26242
const modelPack = require('./model-pack')(port)
const prefix = 'look' + randomBytes(4).toString('hex')
const clients = new Set()
const nbt = fromBot('prismarine-nbt')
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

async function start (shop = false) {
  assert(!server || server.closed)
  const cp = shop ? path.join(cwd, 'shop') + path.delimiter + lib : lib
  const child = spawn('java', ['-Djava.awt.headless=true', '-cp', cp, 'net.infnetwork.snowball.craftov.minestom.Server'], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    ...(shop ? { CRAFTOV_COSMETICS_OWN_ALL: 'false' } : {}),
    ...modelPack.env,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '5',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: path.join(root, 'build/world-content')
  } })
  const run = { child, log: '', stdout: '' }
  server = run
  child.once('close', () => { run.closed = true })
  child.on('error', error => { run.error = error })
  child.stdin.on('error', error => { run.error = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', data => {
      run.log = (run.log + data).slice(-5000)
      if (stream === child.stdout) run.stdout += data
    })
  }
  await wait(() => run.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`)), 'own server', 45000)
}

async function stop () {
  server.stopping = true
  const child = server.child
  child.stdin.write('stop\n')
  await wait(() => server.closed && !clients.size, 'shutdown', 30000)
  assert.equal(child.exitCode, 0)
}

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(prefix + suffix) + '.json')
}

async function login (suffix) {
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  const modelsReady = modelPack.attach(bot)
  clients.add(bot)
  bot.lines = []
  bot.dialogs = []
  bot.inspects = []
  bot._client.on('set_cooldown', ({ cooldownGroup, cooldownTicks }) => {
    if (cooldownGroup === 'craftov:inspect') bot.inspects.push(cooldownTicks)
  })
  bot._client.on('show_dialog', packet => bot.dialogs.push(nbt.simplify(packet.dialog.data)))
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
    const from = bot.lines.length
    bot.chat('/cv ' + cmd)
    return bot.expect(text, from)
  }
  bot.profile = () => JSON.parse(fs.readFileSync(file(suffix), 'utf8'))
  await bot.expect('独立测试档案')
  await wait(modelsReady, 'Craftov pack and inventory projection')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

async function page (bot, command, title) {
  const index = bot.dialogs.length
  bot.chat(command)
  await wait(() => bot.dialogs.length > index && !bot.dialogs.at(-1).title.text.startsWith('新手指引'), `${command} opens ${title}`)
  const dialog = bot.dialogs.at(-1)
  assert(dialog.title.text.includes(title), JSON.stringify(dialog.title))
  return dialog
}

function button (dialog, label) {
  const click = dialog.actions?.find(a => a.label === label)?.action.command
  assert(click, `Missing ${label}: ${JSON.stringify(dialog.actions)}`)
  return click
}

async function twice (bot, token, reply) {
  const index = bot.lines.length
  bot.chat(token)
  bot.chat(token)
  await bot.expect(reply, index)
  bot.chat(token)
  await bot.ask('status', '大厅')
  assert.equal(bot.lines.slice(index).filter(line => line.includes(reply)).length, 1)
}

const fixed = bot => bot.inventory.slots[38]?.componentMap.get('item_model')?.data
const model = (bot, id) => wait(() => fixed(bot) === 'craftov:' + id, `fixed slot ${id}`)

async function inspect (bot, observer, scene) {
  const original = bot.quickBarSlot
  const observed = observer.inspects.length
  const items = () => bot.inventory.slots.map(item => item && [item.type, item.count, item.componentMap.get('item_model')?.data])
  const pressF = () => bot._client.write('block_dig', { status: 6, location: { x: 0, y: 0, z: 0 }, face: 0, sequence: 0 })
  const play = async () => {
    const from = bot.inspects.length
    pressF()
    await wait(() => bot.inspects.slice(from).some(ticks => ticks > 0), `${scene} inspect`, 1500)
    await sleep(150)
    assert.deepEqual(bot.inspects.slice(from).filter(ticks => ticks > 0), [50], scene)
    assert.equal(bot.inspects.at(-1), 50, `${scene} inspect cleared early`)
  }
  bot.setQuickBarSlot(2)
  await sleep(150)
  assert.equal(bot.heldItem?.componentMap.get('use_cooldown')?.data.cooldownGroup, 'craftov:inspect', scene)
  const before = items()
  await play()
  if (scene === 'lobby') {
    await play()
    // Use the named 1.21.11 sprint command together with the held keys.
    const sprint = on => {
      bot._client.write('entity_action', { entityId: bot.entity.id, actionId: on ? 'start_sprinting' : 'stop_sprinting', jumpBoost: 0 })
      bot._client.write('player_input', { inputs: { forward: on, sprint: on } })
    }
    sprint(true)
    await play()
    sprint(false)
  }
  const switched = bot.inspects.length
  bot.setQuickBarSlot(7)
  await wait(() => bot.inspects.slice(switched).includes(0), `${scene} slot switch clears inspect`, 1500)
  bot.setQuickBarSlot(2)
  await sleep(250)
  assert(!bot.inspects.slice(switched).some(ticks => ticks > 0), `${scene} switching back replayed inspect`)
  if (scene === 'lobby') {
    bot.setControlState('sneak', true)
    await sleep(200)
    pressF()
    await sleep(250)
    bot.setControlState('sneak', false)
    assert(!bot.inspects.slice(switched).some(ticks => ticks > 0), 'sneak + F started inspect')
    // Vanilla reports Shift after F, then sends a new hotbar slot in the next input frame.
    const frame = () => bot._client.write('tick_end', {})
    const shift = shift => bot._client.write('player_input', { inputs: { shift } })
    await sleep(200)
    shift(true)
    await sleep(100)
    const released = bot.inspects.length
    pressF(); shift(false); frame(); frame()
    await wait(() => bot.inspects.length > released, 'Shift released in swap frame', 1200)
    pressF(); shift(true); frame(); shift(false); frame()
    await sleep(250)
    assert.deepEqual(bot.inspects.slice(released), [50], 'Shift held on the first frame must suppress inspect')
    const pair = bot.inspects.length
    pressF(); frame(); pressF(); frame(); frame()
    await wait(() => bot.inspects.length >= pair + 2, 'two adjacent swap frames', 1200)
    assert.deepEqual(bot.inspects.slice(pair), [50, 50])
    for (const delay of [0, 250]) {
      bot.setQuickBarSlot(7)
      await wait(() => bot.inspects.at(-1) === 0, 'left slot 3')
      const from = bot.inspects.length
      pressF(); frame()
      if (delay) await sleep(delay)
      bot.setQuickBarSlot(2); frame()
      await wait(() => bot.inspects.length !== from, `F before slot 3 by ${delay} ms`, 1200)
      assert.deepEqual(bot.inspects.slice(from), [50])
    }
    bot.swingArm('right')
    await wait(() => bot.inspects.at(-1) === 0, 'arm animation stops inspect', 1000)
    pressF()
    await sleep(70)
    assert.equal(bot.inspects.at(-1), 0, 'inspect overlapped the arm animation')
    await wait(() => bot.inspects.at(-1) === 50, 'inspect resumes after arm animation', 1500)
    bot.setQuickBarSlot(7)
    await wait(() => bot.inspects.at(-1) === 0, 'slot switch after delayed inspect', 1000)
    bot.setQuickBarSlot(2)
    await sleep(100)
  }
  assert.equal(observer.inspects.length, observed, `${scene} inspect leaked to another player`)
  assert.deepEqual(items(), before, `${scene} inspect changed inventory`)
  bot.setQuickBarSlot(original)
  console.log(`PASS ${scene} private 50-tick inspect, slot cancellation and unchanged inventory`)
}

function seed (suffix, fields) {
  fs.writeFileSync(file(suffix), JSON.stringify({ name: prefix + suffix, uuid: nameToMcOfflineUUID(prefix + suffix),
    receivedStarter: true, tutorialDone: true, briefed: true, level: 8, points: 1000, money: 31000000,
    futureData: { untouched: true }, ...fields }), { flag: 'wx' })
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  fs.accessSync(path.join(root, 'build/world-content/maps/proving.yml'))
  cwd = fs.mkdtempSync(path.join(root, 'build/cosmetic-'))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  seed('f', {})
  seed('q', { stash: [{ id: 'screws', amount: 1, future: 'kept' }], presets: [{ name: '缺额测试',
    slots: { 3: 'screws', 4: 'screws', 5: 'bandage' }, amounts: { 3: 4, 4: 1, 5: 2 } }] })
  seed('a', { loadout: { 3: { id: 'bandage', amount: 2, future: 'kept' } },
    presets: [{ name: '旧档', slots: { 2: 'knife_machete', 4: 'bandage' }, amounts: { 2: 1, 4: 2 }, extension: 7 }] })
  seed('b', { loadout: { 2: { id: 'knife_tactical' } }, stash: [{ id: 'rig_1', contents: [{ id: 'knife_tactical' }] }] })
  await start()
  const a = await login('a')
  const b = await login('b')
  await model(b, 'knife_tactical')
  await wait(() => b.profile().knives?.includes('knife_tactical'), 'permanent legacy ownership')
  assert(!b.profile().loadout['2'] && !b.profile().stash[0].contents)
  assert.deepEqual(b.profile().knives, ['knife_tactical'])
  assert.equal(b.profile().mail.length, 0)
  const home = await page(a, '/cv', '战术终端')
  const looks = await page(a, button(home, '外观'), '外观')
  assert(JSON.stringify(looks.body).includes('craftov:knife_skin/starter_rustport'))
  assert(!/◈|确认购买/.test(JSON.stringify(looks)))
  const equip = button(looks, '锈港')
  b.chat(equip)
  await b.ask('status', '大厅')
  assert.equal(b.profile().money, 31000000)
  await twice(a, equip, '已装备')
  await model(a, 'knife_skin/starter_rustport')
  await inspect(a, b, 'lobby')
  assert.equal(a.profile().money, 31000000)
  assert.equal(a.profile().points, 1000)
  const other = await page(a, '/cv skins', '外观')
  const free = await page(a, button(other, '战术匕首'), '外观')
  assert(!free.actions.some(action => action.label === '解锁外观'))
  await twice(a, button(free, '戈壁'), '已装备')
  assert.deepEqual(a.profile().knives, [])
  assert.deepEqual(a.profile().skins, [])
  assert.equal(a.profile().points, 1000)
  console.log('PASS free looks, unchanged balances, no permanent grants and retained legacy ownership')

  const plans = await page(a, button(await page(a, '/cv', '战术终端'), '配装方案'), '配装方案')
  await twice(a, button(plans, '空方案 2'), '已保存当前配装')
  assert.equal(a.profile().presets.length, 2)
  assert.deepEqual(a.profile().presets[0].slots, { 4: 'bandage' })
  const plan = await page(a, button(await page(a, '/cv presets', '配装方案'), '旧档'), '配装方案')
  await twice(a, button(plan, '一键配装'), '完成配装')
  assert.equal(a.profile().money, 31000000)
  assert.deepEqual(a.profile().loadout, { 4: { id: 'bandage', amount: 2, future: 'kept' } })
  assert.deepEqual(a.profile().stash, [])
  const details = await page(a, button(await page(a, '/cv preset', '配装方案'), '旧档'), '配装方案')
  await twice(a, button(details, '覆盖保存'), '已覆盖配装方案')
  assert.equal(a.profile().presets[0].extension, 7)
  const second = await page(a, button(await page(a, '/cv presets', '配装方案'), '方案 2'), '配装方案')
  await twice(a, button(second, '删除方案'), '已删除配装方案')
  assert.equal(a.profile().presets.length, 1)
  console.log('PASS preset capture, real inventory transfer, overwrite, deletion and opaque fields')
  const q = await login('q')
  const order = await page(q, button(await page(q, '/cv presets', '配装方案'), '缺额测试'), '配装方案')
  const preview = JSON.stringify(order.body)
  for (const text of ['本次预计花费 ◈1,840', '螺丝钉盒 1/4，还缺 3 份', '螺丝钉盒 0/1，还缺 1 份', '商人不出售']) {
    assert(preview.includes(text), preview)
  }
  const before = q.profile()
  assert.equal(before.stash[0].amount, 1)
  await twice(q, button(order, '一键配装'), '部分配装')
  await q.expect('螺丝钉盒 1/4，还缺 3 份')
  await q.expect('螺丝钉盒 0/1，还缺 1 份')
  const after = q.profile()
  assert.equal(after.money, before.money - 1840)
  assert.deepEqual(after.loadout[3], before.stash[0])
  assert(!after.loadout[4])
  assert.equal(after.loadout[5].amount, 2)
  assert.equal(after.stash.length, 0)
  console.log('PASS shortage preview and receipt agree, only retail supplies charged once')
  const slots = await login('f')
  for (let i = 1; i <= 5; i++) {
    const menu = await page(slots, '/cv presets', '配装方案')
    const empty = menu.actions.filter(action => action.label.startsWith('空方案')).map(action => action.label)
    assert.deepEqual(empty, ['空方案 ' + i])
    await twice(slots, button(menu, empty[0]), '已保存当前配装')
    assert.equal(slots.profile().presets[i - 1].name, '方案 ' + i)
  }
  const full = await page(slots, '/cv presets', '配装方案')
  assert(!full.actions.some(action => action.label.startsWith('空方案')))
  assert.equal(slots.profile().presets.length, 5)
  console.log('PASS only the next slot is offered, from an empty list to five saved presets')
  await a.ask('range', '已进入个人靶场')
  await model(a, 'knife_skin/starter_rustport')
  await inspect(a, b, 'range')
  await a.ask('skins', '练习期间不可用')
  await a.ask('leave', '原配装已恢复')
  await a.ask('queue proving', '已加入匹配')
  await a.ask('skins', '大厅未排队')
  await a.expect('行动 #')
  await a.ask('presets', '大厅未排队')
  await model(a, 'knife_skin/starter_rustport')
  await inspect(a, b, 'raid')
  await a.ask('leave confirm', '已放弃本次行动')
  await model(a, 'knife_skin/starter_rustport')
  await stop()
  execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import sys,yaml
out = Path('shop/content'); out.mkdir(parents=True)
config = yaml.safe_load((Path(sys.argv[1])/'src/main/resources/config.yml').read_text())
config['skins']['shop-open'] = True
# Keep all original prices. This Paper setting must never permit a Minestom coin purchase.
config['knives']['coin-unlock'] = True
(out/'config.yml').write_text(yaml.safe_dump(config,allow_unicode=True))`, root], { cwd })
  await start(true)
  const x = await login('a')
  await model(x, 'knife_starter')
  const form = await page(x, button(await page(x, '/cv skins', '外观'), '战术匕首'), '外观')
  assert(JSON.stringify(form.body).includes('暂未定价'))
  assert(!form.actions.some(action => action.label === '解锁外观'))
  const expired = await page(x, button(await page(x, '/cv skins', '外观'), '锈港'), '购买')
  assert(JSON.stringify(expired.body).includes('600 点券'))
  await sleep(5200)
  await twice(x, button(expired, '确认购买'), '确认已过期')
  assert.equal(x.profile().points, 1000)
  const confirm = await page(x, button(await page(x, '/cv skins', '外观'), '锈港'), '购买')
  await twice(x, button(confirm, '确认购买'), '已购买并装备')
  await model(x, 'knife_skin/starter_rustport')
  assert.equal(x.profile().points, 400)
  assert.equal(x.profile().money, 31000000)
  assert.deepEqual(x.profile().skins, ['starter_rustport'])
  assert.deepEqual(x.profile().futureData, { untouched: true })
  const y = await login('b')
  await model(y, 'knife_tactical')
  assert.deepEqual(y.profile().knives, ['knife_tactical'])
  assert.equal(y.profile().mail.length, 0)
  const gobi = await page(y, button(await page(y, '/cv skins', '外观'), '戈壁'), '购买')
  assert(JSON.stringify(gobi.body).includes('680 点券'))
  await twice(y, button(gobi, '确认购买'), '已购买并装备')
  await model(y, 'knife_skin/tactical_gobi')
  assert.equal(y.profile().points, 320)
  assert.equal(y.profile().money, 31000000)
  console.log('PASS real point prices, no form price fallback and permanent ownership after disabling free access')
  const fault = await login('f')
  await fault.ask('operator medic', '已选择干员')
  const payPage = await page(fault, button(await page(fault, '/cv skins', '外观'), '雪线'), '购买')
  const original = fs.readFileSync(file('f'))
  const journal = file('f') + '.unsaved'
  fs.writeFileSync(journal, 'test failure', { flag: 'wx' })
  fault.chat(button(payPage, '确认购买'))
  await wait(() => !clients.has(fault), 'failed purchase disconnected')
  assert.match(fault.failure?.message, /档案读写失败/)
  assert(!fault.lines.some(line => line.includes('已购买并装备')))
  assert.deepEqual(fs.readFileSync(file('f')), original)
  fs.unlinkSync(journal)
  console.log('PASS expired confirmation and interrupted purchase without debit or grant')
  await stop()
  await start()
  const back = await login('a')
  await model(back, 'knife_skin/starter_rustport')
  assert.equal(back.profile().points, 400)
  assert.equal(back.profile().money, 31000000)
  assert.deepEqual(back.profile().skins, ['starter_rustport'])
  assert.equal(back.profile().presets.length, 1)
  await stop()
  console.log('PASS queue and raid lock, loss, restart, per-form selections and independent balances')
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => bot.lines.slice(-7)), server?.log)
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
