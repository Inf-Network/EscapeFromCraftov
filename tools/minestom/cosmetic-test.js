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
const swap = bot => bot._client.write('block_dig', { status: 6, location: { x: 0, y: 0, z: 0 }, face: 0, sequence: 0 })

async function startPreview (bot, label, id, other) {
  bot.setQuickBarSlot(5)
  const looks = await page(bot, '/cv skins', '外观 · 新手战术刀')
  const entry = button(looks, '预览检视')
  assert(JSON.stringify(looks.body).includes(entry), 'missing first-screen preview link')
  const choices = await page(bot, entry, '预览检视 · 新手战术刀')
  assert.deepEqual(choices.actions.map(a => a.label), ['默认外观', '锈港', '雪线', '警戒'])
  const token = button(choices, label)
  const dialogs = bot.dialogs.length
  const from = bot.inspects.length
  if (other) {
    const slot = other.quickBarSlot
    const look = fixed(other)
    other.chat(token)
    await other.ask('status', '大厅')
    assert.equal(other.quickBarSlot, slot, 'another player used a preview token')
    assert.equal(fixed(other), look)
    assert.equal(bot.quickBarSlot, 5)
  }
  bot.chat(token)
  await wait(() => fixed(bot) === 'craftov:' + id && bot.quickBarSlot === 2, `selected preview ${label}`, 1500)
  assert.equal(bot.heldItem.componentMap.get('use_cooldown')?.data.cooldownGroup, 'craftov:inspect')
  await wait(() => bot.inspects.slice(from).some(ticks => ticks > 0), `preview animation ${label}`, 1500)
  assert.deepEqual(bot.inspects.slice(from).filter(ticks => ticks > 0), [50])
  assert.equal(bot.dialogs.length, dialogs)
  return { token, dialogs }
}

async function freePreview (a, b) {
  const observed = b.inspects.length
  const leaked = []
  const watch = ({ entityId, equipments }) => {
    if (entityId !== a.entity.id) return
    for (const { item } of equipments) {
      if (item?.components?.some(c => c.type === 'item_model' && c.data === 'craftov:knife_starter')) leaked.push(item)
    }
  }
  b._client.on('entity_equipment', watch)
  const { token, dialogs } = await startPreview(a, '默认外观', 'knife_starter', b)
  await wait(() => a.dialogs.length > dialogs && a.quickBarSlot === 5 && fixed(a) === 'craftov:knife_skin/starter_rustport',
    'preview restores the slot and returns to the same form', 4000)
  assert.equal(a.dialogs.at(-1).title.text, '外观 · 新手战术刀')
  b._client.off('entity_equipment', watch)
  assert.deepEqual(leaked, [])
  assert.equal(b.inspects.length, observed)
  const from = a.inspects.length
  a.chat(token)
  await a.ask('status', '大厅')
  await sleep(350)
  assert.equal(a.inspects.length, from, 'consumed preview token replayed')
  assert.equal(a.quickBarSlot, 5)
  assert.equal(fixed(a), 'craftov:knife_skin/starter_rustport')
}

async function lockedPreview (bot) {
  const before = bot.profile()
  assert.equal(before.points, 1000)
  assert(!before.skins.includes('starter_rustport'))
  const preview = () => startPreview(bot, '锈港', 'knife_skin/starter_rustport')
  const original = () => fixed(bot) === 'craftov:knife_starter'
  const cut = await preview()
  assert.deepEqual(bot.profile(), before, 'unpaid preview wrote to the profile')
  bot.setQuickBarSlot(7)
  await wait(() => original() && bot.inspects.at(-1) === 0, 'slot change cancels the preview', 1000)
  await sleep(2800)
  assert.equal(bot.quickBarSlot, 7)
  assert.equal(bot.dialogs.length, cut.dialogs, 'slot change reopened cosmetics')

  const roundTrip = await preview()
  bot.setQuickBarSlot(7)
  bot.setQuickBarSlot(2)
  await wait(() => original() && bot.inspects.at(-1) === 0, 'rapid change and return must cancel', 1000)
  await sleep(2800)
  assert.equal(bot.quickBarSlot, 2, 'rapid change replaced the final selection')
  assert.equal(bot.dialogs.length, roundTrip.dialogs, 'rapid change reopened cosmetics')

  await preview()
  const plans = await page(bot, '/cv presets', '配装方案')
  await wait(original, 'opening another menu cancels the preview', 1000)
  await sleep(3100)
  assert.equal(bot.dialogs.at(-1), plans, 'preview replaced a newer menu')
  assert(original())

  const replay = await preview()
  const started = Date.now()
  await sleep(1500)
  assert.equal(fixed(bot), 'craftov:knife_skin/starter_rustport')
  const from = bot.inspects.length
  swap(bot)
  await wait(() => bot.inspects.slice(from).includes(50), 'F replays preview animation', 900)
  // A new 50-tick lifetime here would keep the unpaid look until about 4000 ms.
  await wait(() => original() && bot.quickBarSlot === 5 && bot.dialogs.length > replay.dialogs,
    'F extended the unpaid preview', 3300 - (Date.now() - started))
  assert.equal(bot.dialogs.at(-1).title.text, '外观 · 新手战术刀')
  assert.deepEqual(bot.profile(), before, 'preview changed points, ownership or saved selections')
  console.log('PASS private preview, token isolation, slot and menu interruption, fixed lifetime and unchanged profile')
}

async function inspect (bot, observer, scene) {
  const original = bot.quickBarSlot
  const observed = observer.inspects.length
  const items = () => bot.inventory.slots.map(item => item && [item.type, item.count, item.componentMap.get('item_model')?.data])
  const pressF = () => swap(bot)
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
  seed('v', {})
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
  await freePreview(a, b)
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
  b.chat(`/party invite ${a.username}`)
  await b.expect('已发出邀请')
  a.chat('/party accept')
  await a.expect('已加入小队')
  const partyPreview = await startPreview(a, '默认外观', 'knife_starter')
  const offset = a.lines.length
  b.chat('/cv queue proving')
  b.chat('/cv cancel')
  await a.expect('已加入匹配', offset)
  await a.expect('已取消匹配', offset)
  await wait(() => fixed(a) === 'craftov:knife_skin/starter_rustport' && a.quickBarSlot === 5,
    'leader signup interrupted a member preview', 1000)
  await sleep(2900)
  assert(!a.dialogs.slice(partyPreview.dialogs).some(d => d.title.text.startsWith('外观 · ')))
  a.chat('/party leave')
  await a.expect('已离开小队')
  console.log('PASS immediate party signup and cancellation abandon the member preview')
  const queuedPreview = await startPreview(a, '默认外观', 'knife_starter')
  await a.ask('queue proving', '已加入匹配')
  await a.ask('skins', '大厅未排队')
  await a.expect('行动 #')
  await a.ask('presets', '大厅未排队')
  await model(a, 'knife_skin/starter_rustport')
  await inspect(a, b, 'raid')
  assert(!a.dialogs.slice(queuedPreview.dialogs).some(d => d.title.text.startsWith('外观 · ')), 'queue reopened cosmetics')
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
  await lockedPreview(x)
  const visitor = await login('v')
  await model(visitor, 'knife_starter')
  await startPreview(visitor, '雪线', 'knife_skin/starter_snowline')
  visitor.quit()
  await wait(() => !clients.has(visitor), 'preview logout')
  await sleep(500)
  const fresh = await login('v')
  await model(fresh, 'knife_starter')
  await sleep(3000)
  assert.equal(fixed(fresh), 'craftov:knife_starter')
  assert(!fresh.dialogs.some(dialog => dialog.title.text.startsWith('外观 · ')))
  assert.deepEqual(fresh.inspects, [])
  assert(!fresh.profile().skins.includes('starter_snowline'))
  console.log('PASS disconnect during preview cannot repaint or reopen on a fresh connection')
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
