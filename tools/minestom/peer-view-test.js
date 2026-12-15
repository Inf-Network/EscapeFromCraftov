// Vanilla 1.21.11 protocol, one actor, packed/unpacked observers and a second simultaneous raid.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { createHash, randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { Vec3 } = fromBot('vec3')
const host = '127.0.0.1', port = 27744, origin = 27745
const angled = process.argv.includes('--angle')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const pack = path.join(root, 'build/minestom/pack/craftov.zip')
const sha = createHash('sha1').update(fs.readFileSync(pack)).digest('hex')
const clients = new Set()
const sessions = []
const prefix = 'pv' + randomBytes(4).toString('hex')
let cwd, server, failure, closed, log = ''
function listeners (number) {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${number}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(s => /^[pn]/.test(s))
}
async function wait (check, label, timeout = 10000) {
  const end = Date.now() + timeout
  for (;;) {
    if (failure) throw failure
    if (closed) throw Error('unexpected server exit')
    const value = check()
    if (value) return value
    if (Date.now() > end) throw Error('timeout: ' + label)
    await sleep(25)
  }
}
async function start () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  for (const number of [port, origin]) assert.deepEqual(listeners(number), [])
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/peer-view-'))
  if (angled) {
    // Match the side-view capture: observer behind the stationary actor, no incidental movement.
    const content = path.join(cwd, 'content')
    fs.mkdirSync(path.join(content, 'maps'), { recursive: true })
    fs.symlinkSync(path.join(root, 'build/world-content/templates'), path.join(content, 'templates'))
    const spawns = [{ group: 1, x: 13.5, y: 65, z: 92.9, yaw: 42 },
      { group: 1, x: 13.5, y: 65, z: 95.5, yaw: 180 }, { group: 2, x: 17.5, y: 65, z: 95.5, yaw: 180 }]
    const extracts = [{ type: 'ALWAYS', name: '常驻', x: 20.5, y: 65, z: 94.25, radius: 2, seconds: 2 }]
    fs.writeFileSync(path.join(content, 'maps/proving.yml'), JSON.stringify({ id: 'proving', spawns, extracts }), { flag: 'wx' })
  }
  server = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    JAVA_OPTS: '-Djava.awt.headless=true -Dminestom.chunk-view-distance=6', CRAFTOV_AUTH: 'local',
    CRAFTOV_PORT: String(port), CRAFTOV_PACK_FILE: pack, CRAFTOV_PACK_PORT: String(origin),
    CRAFTOV_CONTENT: 'content', CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '30', ...require('./spawn-fixture')
  } })
  server.once('close', () => { closed = true })
  server.on('error', e => { failure = e })
  server.stdin.on('error', e => { failure = e })
  for (const s of [server.stdout, server.stderr]) s.setEncoding('utf8').on('data', data => { log = (log + data).slice(-12000) })
  await wait(() => log.includes(`${host}:${port} maps=[proving]`), 'private server', 45000)
}
const component = (item, type) => item?.components?.find(c => c.type === type)?.data
const flags = item => component(item, 'custom_model_data')?.flags
const model = item => component(item, 'item_model')
const low = item => flags(item)?.[0] && component(item, 'consumable')?.animation === 'crossbow'
const raised = item => flags(item)?.[0] === false && component(item, 'charged_projectiles')?.projectiles?.length === 1
// The vanilla paper model is implicit in the wire patch.
const paper = fromBot('minecraft-data')('1.21.11').itemsByName.paper.id
const plain = item => item?.itemId === paper && (model(item) == null || model(item) === 'minecraft:paper') && !flags(item) && !component(item, 'consumable') && !component(item, 'charged_projectiles')

// Audit every delta, including lobby spawn and transient refreshes between the asserted poses.
function audit (viewer, actor) {
  const counts = Array(8).fill(0)
  for (const event of viewer.wire) {
    const { id, slot, item } = event
    if (id !== actor.entity.id || !item) continue
    counts[slot]++
    if (!item.itemCount) continue
    assert.equal(item.itemCount, 1, `private count on slot ${slot}`)
    const allowed = ['item_model']
    if (slot === 0 && (low(item) || raised(item))) {
      allowed.push('custom_model_data', low(item) ? 'consumable' : 'charged_projectiles')
      const data = component(item, 'custom_model_data')
      assert.equal(data.flags.length, 2)
      assert.equal(data.strings.length, 5)
      assert.deepEqual(data.colors, [])
      assert.deepEqual(data.floats, [])
      if (raised(item)) {
        const [marker] = component(item, 'charged_projectiles').projectiles
        assert.equal(marker.itemCount, 1)
        assert.equal(marker.addedComponentCount, 0)
      }
    }
    if (slot >= 2 && slot <= 5) allowed.push('equippable')
    for (const { type } of item.components) {
      assert(allowed.includes(type), `${viewer.username} received private ${type} on slot ${slot} of ${actor.username}`)
    }
    assert.equal(item.removedComponentCount, 0)
  }
  return counts
}

async function join (suffix, mode) {
  for (const number of [port, origin]) assert.deepEqual(listeners(number), [`p${server.pid}`, `n${host}:${number}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ host, port, username, version: '1.21.11', auth: 'offline', viewDistance: 6, logErrors: false })
  clients.add(bot)
  sessions.push(bot)
  bot.lines = []
  bot.wire = []
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.on('kicked', e => { if (clients.has(bot)) failure = Error(JSON.stringify(e)) })
  bot.on('error', e => { if (clients.has(bot)) failure = e })
  bot.on('end', () => { if (clients.delete(bot)) failure = Error('unexpected disconnect ' + username) })
  bot._client.once('add_resource_pack', packet => {
    if (packet.hash !== sha || packet.url !== `http://${host}:${origin}/craftov-${sha}.zip`) return (failure = Error('wrong pack'))
    bot.reply = loaded => {
      for (const result of loaded ? [3, 4, 0] : [1]) bot._client.write('resource_pack_receive', { uuid: packet.uuid, result })
    }
    if (mode !== 'late') bot.reply(mode === 'packed')
  })
  bot._client.on('respawn', () => bot.wire.push({ transfer: true }))
  bot._client.on('spawn_entity', p => bot.wire.push({ id: p.entityId, yaw: p.yaw, torso: p.headPitch }))
  bot._client.on('entity_head_rotation', p => bot.wire.push({ id: p.entityId, head: p.headYaw }))
  bot._client.on('entity_equipment', p => {
    for (const { slot, item } of p.equipments) bot.wire.push({ id: p.entityId, slot, item })
  })
  bot._client.on('entity_metadata', p => {
    for (const m of p.metadata) if (m.key === 8 && typeof m.value === 'number') bot.wire.push({ id: p.entityId, use: m.value & 3 })
  })
  bot._client.on('entity_destroy', p => { for (const id of p.entityIds) bot.wire.push({ id, gone: true }) })
  bot.ask = async (cmd, text) => {
    const mark = bot.lines.length
    bot.chat(cmd)
    return wait(() => bot.lines.slice(mark).find(s => s.includes(text)), `${username} ${text}`)
  }
  bot.profile = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')))
  bot.hand = id => bot.wire.findLast(e => e.id === id && e.slot === 0)?.item
  bot.use = id => bot.wire.findLast(e => e.id === id && e.use != null)?.use
  await wait(() => bot.reply && bot.lines.some(s => s.includes('独立测试档案')), 'login ' + username)
  if (mode === 'packed') await wait(() => bot.inventory.slots[44]?.componentMap.get('item_model')?.data === 'craftov:ui/terminal', 'pack confirmed')
  return bot
}
async function quit (bot) {
  clients.delete(bot)
  bot.quit()
  await sleep(500)
}
async function exercise () {
  const a = await join('A', 'packed')
  let b = await join('B', 'packed')
  const c = await join('C', 'late')
  await a.ask(`/party invite ${b.username}`, '已发出邀请')
  await b.ask('/party accept', '已加入小队')
  await Promise.all([a.ask('/cv queue proving NORMAL trio casual nofill', '行动 #'), c.ask('/cv queue proving NORMAL solo', '行动 #')])
  await wait(() => b.lines.some(s => s.includes('行动 #')), 'mate deployed')
  const id = a.entity.id, own = a.profile()
  assert(own.activeRaid && own.activeRaid === b.profile().activeRaid && own.activeRaid === c.profile().activeRaid)
  await wait(() => low(b.hand(id)) && b.use(id) === 1 && plain(c.hand(id)), 'per-recipient low pose')
  for (const viewer of [b, c]) {
    const spawn = viewer.wire.findLast(e => e.id === id && e.torso != null)
    const look = viewer.wire.slice(viewer.wire.indexOf(spawn) + 1).find(e => e.id === id && e.head != null)
    if (angled) assert.equal(spawn.yaw, 29) // 42 degrees in the vanilla rotation byte
    assert.equal(look.head, spawn.yaw, 'original head orientation follows spawn')
    const turn = (spawn.torso - spawn.yaw + 384) % 256 - 128
    console.log('spawn yaw, torso, head', spawn.yaw, spawn.torso, look.head, viewer === b ? 'packed' : 'plain')
    if (viewer === b) assert(Math.abs(turn - 32.6) <= 1, 'low carry body turn')
    else assert.equal(turn, 0)
  }
  const original = model(b.hand(id))
  const ownerSlot = a.inventory.slots[36]
  assert.equal(ownerSlot.name, 'paper')
  assert.equal(ownerSlot.componentMap.get('item_model').data, original)
  assert(!ownerSlot.componentMap.has('consumable') && !ownerSlot.componentMap.has('charged_projectiles'))
  const personal = () => a.inventory.slots.map(i => i && [i.type, i.count, i.componentMap.get('item_model')?.data])
  const inventory = personal()
  assert(ownerSlot.componentMap.has('lore'))
  assert(a.inventory.slots[39].count > 1)
  assert(a.inventory.slots[39].componentMap.has('lore'))
  const packedSlots = audit(b, a), plainSlots = audit(c, a)
  for (let i = 0; i <= 5; i++) {
    assert(packedSlots[i] && plainSlots[i], `missing equipment slot ${i}`)
    if (i >= 2) {
      // The starter's chest and head have wearable assets. Bag and rig only have item models.
      const worn = b.wire.findLast(e => e.id === id && e.slot === i).item
      assert(model(worn)?.startsWith('craftov:'), JSON.stringify(worn))
      assert.equal(!!component(worn, 'equippable')?.model, i >= 4, JSON.stringify(worn))
      assert(c.wire.some(e => e.id === id && e.slot === i && e.item.itemCount === 1 && !component(e.item, 'equippable')))
    }
  }
  a.setQuickBarSlot(3)
  await wait(() => model(b.hand(id)) === a.inventory.slots[39].componentMap.get('item_model').data && b.use(id) === 0, 'ordinary stack')
  assert.equal(b.hand(id).itemCount, 1)
  assert.equal(c.hand(id).itemCount, 1)
  assert.equal(a.heldItem.count, inventory[39][1])
  a.setQuickBarSlot(0)
  await wait(() => low(b.hand(id)), 'return to hand animation')
  await wait(() => a.inventory.slots[36]?.componentMap.get('damage')?.data !== 1, 'draw transition')
  console.log('PASS low posture, mixed pack status, original owner slot', original)
  const d = await join('D', 'packed')
  await d.ask('/cv queue proving NORMAL solo', '行动 #')
  assert.notEqual(d.profile().activeRaid, own.activeRaid)
  const elsewhere = d.wire.length
  a.setControlState('sneak', true)
  await wait(() => flags(b.hand(id))?.[1], 'crouching variant')
  a.setControlState('sneak', false)
  await wait(() => flags(b.hand(id))?.[1] === false, 'standing variant')
  a.activateItem()
  await wait(() => raised(b.hand(id)) && b.use(id) === 0, 'focus')
  assert(plain(c.hand(id)) && c.use(id) === 0)
  a.deactivateItem()
  await wait(() => low(b.hand(id)) && b.use(id) === 1, 'focus release')
  assert.deepEqual(personal(), inventory)
  assert.deepEqual(a.profile(), own)
  assert(!c.wire.some(e => e.id === id && (e.use || (e.item && model(e.item)?.startsWith('craftov:')))))
  c.reply(true)
  await wait(() => low(c.hand(id)) && c.use(id) === 1, 'late pack refresh')
  console.log('PASS crouch, focus and release, late pack refresh, unmodified inventory and profile')
  await a.look(0, .8, true)
  a.swingArm('right')
  await wait(() => raised(b.hand(id)) && raised(c.hand(id)), 'confirmed action')
  await wait(() => low(b.hand(id)) && low(c.hand(id)), 'brief action expired')
  const mark = b.wire.length
  a._client.write('block_dig', { status: 4, location: new Vec3(0, 0, 0), face: 1, sequence: 1 })
  await wait(() => a.inventory.slots[36]?.componentMap.get('damage')?.data === 2, 'restore')
  await sleep(250)
  const during = b.wire.length
  await sleep(450)
  assert(low(b.hand(id)) && b.use(id) === 1 && b.wire.length > mark)
  assert(!b.wire.slice(during).some(e => e.id === id && e.use === 0), 'low loop reset during restore')
  a.setQuickBarSlot(2)
  await wait(() => b.use(id) === 0 && model(b.hand(id)) !== original && !low(b.hand(id)), 'switch clears use')
  a.setQuickBarSlot(0)
  await wait(() => low(b.hand(id)), 'slot restored')
  assert.deepEqual(personal(), inventory)
  assert(!a.wire.some(e => e.id === id && e.item && (low(e.item) || raised(e.item))))
  console.log('PASS accepted action, temporary pose, restore animation and slot cleanup')
  await quit(b)
  b = await join('B', 'plain')
  await wait(() => b.lines.some(s => s.includes('行动 #')) && plain(b.hand(id)), 'rejoin without pack')
  assert.equal(b.use(id), 0)
  assert(!b.wire.some(e => e.id === id && (e.use || (e.item && model(e.item)?.startsWith('craftov:')))))
  assert(!d.wire.slice(elsewhere).some(e => e.id === id), 'actor data reached a separate instance')
  await a.ask('/cv leave confirm', '已放弃')
  await wait(() => c.wire.some(e => e.id === id && e.gone), 'actor removal')
  const gone = c.wire.findLastIndex(e => e.id === id && e.gone)
  await sleep(600)
  assert(!c.wire.slice(gone + 1).some(e => e.id === id), 'stale posture after exit')
  const totals = Array(8).fill(0)
  for (const viewer of sessions) for (const actor of sessions) if (actor !== viewer) {
    audit(viewer, actor).forEach((count, slot) => { totals[slot] += count })
  }
  console.log('PASS every peer equipment update whitelisted, packets by slot', totals)
  console.log('PASS late tracker, same-map raid isolation and no actor packets after removal')
}
async function close () {
  for (const bot of clients) { clients.delete(bot); bot.quit() }
  if (server && !closed) {
    server.stdin.end('stop\n')
    for (let n = 0; !closed && n < 600; n++) await sleep(50)
    if (!closed) { server.kill('SIGKILL'); throw Error('shutdown timeout') }
    assert.equal(server.exitCode, 0)
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
  for (const number of [port, origin]) assert.deepEqual(listeners(number), [])
  assert(!log.includes(' ERROR '), log.slice(-1500))
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
start().then(exercise).catch(e => {
  console.error(e, JSON.stringify([...clients].map(b => [b.username, b.lines.slice(-1), b.wire.slice(-3)])).slice(0, 1200), log.slice(-500))
  process.exitCode = 1
}).finally(close).catch(e => { console.error(e); process.exitCode = 1 })
