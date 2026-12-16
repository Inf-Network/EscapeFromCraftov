// node tools/minestom/inf-search-test.js after installDist. No pack download or external server.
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
const { simplify } = fromBot('prismarine-nbt')
const { javaGlyphs } = require('./perf/graphic-title')
const parser = fromBot('minecraft-protocol').createDeserializer({ version: '1.21.11', state: 'play', isServer: false })
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const host = '127.0.0.1', port = 27181
const atlas = require('../../platform/minestom/src/main/resources/hud/atlas.json')
const pack = require('./model-pack')(port, atlas.sha1)
const prefix = 'Icon' + randomBytes(4).toString('hex')
const clients = new Set()
// The protocol omits an unchanged default model, e.g. a plain clock or hopper.
const model = item => item && (item.componentMap.get('item_model')?.data ?? 'minecraft:' + item.name)
const active = 'ui/search_active', hidden = 'ui/search_hidden', all = 'ui/info_take_all'
const loot = ['tape', 'screws', 'quantum_cpu', 'pocket_watch', 'gold_bar']
const bundled = new Set([active, hidden, all, 'tape', 'screws', 'quantum_cpu'])
let expanded
const vanilla = { [active]: 'clock', [hidden]: 'gray_stained_glass_pane', [all]: 'hopper',
  tape: 'string', screws: 'iron_nugget', quantum_cpu: 'amethyst_shard', pocket_watch: 'amethyst_shard',
  gold_bar: 'gold_ingot', 'ui/terminal': 'compass' }
const carry = '已放入行动背包'
const file = name => path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(name) + '.json')
let cwd, child, failure, closed, stopping, log = ''

function fixtures () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  cwd = fs.mkdtempSync(path.join(root, 'build/inf-search-bot-'))
  // Deterministic order on a private map. Let the real drop code choose stack counts.
  expanded = JSON.parse(execFileSync('python3', ['-B', '-c', `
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
base.update(id='icons', test=False, ai=[], bosses=[], switches=[], extracts=[exit])
# Keep all three viewers beside one another rather than between a peer and the crate.
base['spawns'] = [dict(group=i, x=106.5, y=65, z=z) for i, z in enumerate((12.5, 13.5, 14.5), 1)]
base['containers'] = [dict(type='crate', x=104.5, y=65, z=13.5)]
(out/'maps/icons.yml').write_text(yaml.safe_dump(base,allow_unicode=True))
overlay = Path('fixture/content')
overlay.mkdir(parents=True)
config, loot = [yaml.safe_load((root/'src/main/resources'/(name+'.yml')).read_text()) for name in ('config','loot')]
config['ai']['operator-chance'] = [0,0,0]
config['search']['seconds'] = {k:1.5 for k in ('WHITE','GREEN','BLUE','PURPLE','GOLD','RED')}
loot['containers']['crate'].update(items=[0,0], categories={'COLLECTIBLE':1}, rarity={'RED':1})
loot['jackpots'] = dict.fromkeys(sys.argv[2:],1.0)
for key,data in [('config',config),('loot',loot)]:
    (overlay/(key+'.yml')).write_text(yaml.safe_dump(data,allow_unicode=True,sort_keys=False))
items = yaml.safe_load((root/'src/main/resources/items.yml').read_text())['items']
print(json.dumps({key:item['name'] for key,item in items.items() if item.get('category') in ('VALUABLE','COLLECTIBLE')}))
`, root, ...loot], { cwd, encoding: 'utf8' }))
  assert.equal(Object.keys(expanded).length, 43)
  for (const id of loot) assert(expanded[id], `expected a bundled v2 item: ${id}`)
  fs.mkdirSync(path.dirname(file(prefix)), { recursive: true })
  for (const suffix of 'ABCDEFGHI') {
    const name = prefix + suffix
    fs.writeFileSync(file(name), JSON.stringify({ name, uuid: nameToMcOfflineUUID(name), receivedStarter: true,
      briefed: true, tutorialDone: true, level: 8, money: 150000, autoInsure: false, secureTier: 1,
      stash: [], secure: [], loadout: { 36: { id: 'pack_3', amount: 1 }, 37: { id: 'rig_3', amount: 1 } },
      taskDay: Math.floor((Date.now() - 14400000) / 86400000),
      tasks: ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 10 })) }), { flag: 'wx' })
  }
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
  assert.deepEqual(listener(), [], `${port} already in use`)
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
  await wait(() => log.includes(`${host}:${port} maps=[icons]`), 'own server', 45000)
  assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
  const directory = execFileSync('lsof', ['-a', '-p', String(child.pid), '-d', 'cwd', '-Fn'], { encoding: 'utf8' })
  assert(directory.split('\n').includes('n' + fs.realpathSync(cwd)), 'wrong server directory')
}

// Decode one title at a time. Spacing, the prompt and the rest of the HUD can use
// identical code points in different fonts, and text can span several children.
function readTitle (raw) {
  const title = simplify(parser.parsePacketBuffer(javaGlyphs(raw)).data.params.title)
  const frame = { text: '', band: false, vitals: false, dot: false }
  function visit (part, font) {
    if (Array.isArray(part)) {
      for (const child of part) visit(child, font)
    } else if (typeof part === 'string') {
      if (font === 'betterhud:hud_craftov_hud_text_1_55_1') frame.text += part
      if (font === 'betterhud:hud_craftov_hud_image') {
        frame.band ||= part.includes(String.fromCodePoint(atlas.images.prompt_band[0]))
        frame.vitals ||= part.includes(String.fromCodePoint(atlas.images.panel_vitals[0]))
      }
      if (font === 'betterhud:hud_craftov_crosshair_image') {
        frame.dot ||= part.includes(String.fromCodePoint(atlas.center.crosshair_16[0]))
      }
    } else if (part && typeof part === 'object') {
      visit(part.text ?? part[''], part.font || font)
      visit(part.extra, part.font || font)
    }
  }
  visit(title)
  return frame
}

async function login (suffix, mode, packed, icons = 0) {
  assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host, port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  bot.lines = []
  bot.mode = mode
  bot.packed = packed
  bot.phases = []
  bot.offers = 0
  bot.icons = icons
  bot.caps = []
  bot.hudFrames = 0
  bot.bars = new Map()
  bot.strips = []
  bot._client.on('packet', (p, meta, raw) => {
    if (!packed || meta.name !== 'boss_bar') return
    if (p.action === 1) return bot.bars.delete(p.entityUUID)
    if (p.action === 0 || (p.action === 3 && bot.bars.has(p.entityUUID))) {
      try { bot.bars.set(p.entityUUID, readTitle(raw)) } catch (error) { failure ||= error }
    }
  })
  bot._client.on('action_bar', p => bot.strips.push(pack.text(p.text)))
  const send = (channel, version = 1) => bot._client.write('custom_payload', { channel, data: Buffer.from([version]) })
  bot.advertiseIcons = version => {
    send('craftov:icons_caps', version)
    bot.caps.push(version)
  }
  bot._client.on('custom_payload', ({ channel, data }) => {
    try {
      if (channel === 'craftov:hello') {
        assert.deepEqual([...data], [1])
        assert.equal(++bot.offers, 1)
        if (mode !== 'vanilla') send(channel)
      } else if (mode === 'inf' && channel === 'craftov:hud_offer' && data[0]) {
        send('craftov:hud_ack')
      } else if (mode === 'inf' && channel === 'craftov:hud') {
        if (++bot.hudFrames % 4 === 0) send('craftov:hud_ack')
      } else if (channel === 'craftov:state') {
        assert.equal(bot.offers, 1)
        assert.notEqual(mode, 'vanilla')
        assert.equal(data.length, 1)
        bot.phases.push(data[0])
        if (bot.phases.length === 1) {
          assert.equal(data[0], 0, 'expected lobby confirmation')
          // Keep a late upgrade in the no-pack round. Use the shipped v2-first order otherwise.
          if (icons === 2 && packed) bot.advertiseIcons(2)
          if (icons >= 1) bot.advertiseIcons(1)
          if (icons === 2 && !packed) bot.advertiseIcons(2)
        }
      }
    } catch (error) { failure ||= error }
  })
  // Model the two pack replies locally, without fetching anything from the advertised URL.
  bot._client.once('add_resource_pack', ({ uuid, url, hash }) => {
    if (!uuid || url !== pack.env.CRAFTOV_PACK_URL || hash !== pack.env.CRAFTOV_PACK_SHA1) {
      failure = Error('Unexpected pack offer')
      return
    }
    for (const result of packed ? [3, 4, 0] : [1]) bot._client.write('resource_pack_receive', { uuid, result })
  })
  bot.on('messagestr', (s, type) => { if (type !== 'game_info') bot.lines.push(s) })
  bot.on('kicked', reason => { if (!stopping) failure = Error(JSON.stringify(reason)) })
  bot.on('error', e => { failure = e })
  bot.once('end', () => {
    clients.delete(bot)
    if (!stopping && !bot.leaving) failure ||= Error('Disconnected ' + username)
  })
  for (const kind of ['window_items', 'set_slot']) bot._client.on(kind, packet => {
    const page = bot.currentWindow
    if (!page || packet.windowId !== page.id) return
    page.state = packet.stateId
    if (kind === 'window_items') page.syncs = (page.syncs || 0) + 1
  })
  bot.expect = (text, mark = 0) => wait(() => bot.lines.slice(mark).find(s => s.includes(text)), username + ' ' + text)
  bot.saved = () => JSON.parse(fs.readFileSync(file(username), 'utf8'))
  await bot.expect('独立测试档案')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  await wait(() => bot.offers && (mode === 'vanilla' || bot.phases.length) &&
    log.includes(`player=${username} status=${packed ? 'SUCCESSFULLY_LOADED' : 'DECLINED'}`) &&
    model(bot.inventory.slots[44]) === icon(bot, 'ui/terminal'), 'handshake and pack response')
  return bot
}

function icon (bot, id) {
  if ((bot.icons >= 1 && bundled.has(id)) || (bot.icons === 2 && Object.hasOwn(expanded, id))) {
    return 'craftov_enhancement:' + id
  }
  return bot.packed ? 'craftov:' + id : 'minecraft:' + vanilla[id]
}

const current = bot => bot.currentWindow?.syncs && bot.currentWindow
const ticket = page => ({ id: page.id, state: page.state })
function click (bot, page, slot) {
  assert(Number.isInteger(page.state))
  bot._client.write('window_click', { windowId: page.id, stateId: page.state, slot, mouseButton: 0, mode: 0,
    changedSlots: [], cursorItem: null })
}

function crate (bot) {
  return wait(() => Object.values(bot.entities).find(e => e.name === 'interaction' &&
    Math.hypot(e.position.x - 104.5, e.position.y - 65, e.position.z - 13.5) < 0.1), 'shared crate')
}

const hud = bot => bot.bars.size === 1 && bot.bars.values().next().value

async function expectPrompt (bot, action) {
  assert(!bot.currentWindow)
  if (action) await bot.lookAt((await crate(bot)).position.offset(0, 0.4, 0), true)
  else await bot.look(-Math.PI / 2, 0, true)
  const expected = action ? `[右键] ${action} 杂物箱` : ''
  await wait(() => {
    const frame = hud(bot)
    return !bot.currentWindow && frame && frame.dot && frame.vitals === (bot.mode !== 'inf') &&
      frame.band === Boolean(action) && frame.text === expected
  }, `${bot.mode} ${expected || 'dot without prompt away from crate'}`)
}

function hiddenPrompt (bot) {
  if (!current(bot)) return false
  if (bot.mode === 'inf') return bot.bars.size === 0
  const frame = hud(bot)
  return frame && frame.vitals && !frame.band && !frame.text
}

async function search (bot) {
  const hit = await crate(bot)
  await bot.activateEntityAt(hit, hit.position.offset(0, 0.4, 0))
  return wait(() => current(bot), 'crate opens')
}

// Compare the actual shared slots. A namespace change must preserve count, material, name and lore.
function shape (item) {
  return item && [item.type, item.count, [...item.componentMap].filter(([key]) => key !== 'item_model')]
}

async function views (viewers, ids) {
  const expected = [...ids, ...Array(8 - ids.length).fill(null), all]
  await wait(() => viewers.every(bot => {
    const w = current(bot)
    return w && w.inventoryStart === 9 && expected.every((id, i) => id === null
      ? !w.slots[i] : model(w.slots[i]) === icon(bot, id))
  }), 'shared slots ' + ids.join(' '))
  const left = current(viewers[0]).slots.slice(0, 9)
  const reference = left.map(shape)
  for (const bot of viewers) {
    const slots = current(bot).slots.slice(0, 9)
    if (bot !== viewers[0]) assert.deepEqual(slots.map(shape), reference)
    assert.equal(model(current(bot).slots.at(-1)), icon(bot, 'ui/terminal'))
    assert(!current(bot).selectedItem)
    for (const [i, id] of ids.entries()) {
      const item = slots[i]
      assert(item.componentMap.has('custom_name'))
      if (loot.includes(id)) assert(item.componentMap.has('lore'))
      if (id === active || id === hidden) {
        const text = JSON.stringify(item.components)
        assert(text.includes(id === active ? '搜索中' : '未搜索'))
        assert(!loot.some(key => text.includes(key) || text.includes(expanded[key])), `${bot.username} unrevealed item leaked`)
      }
    }
  }
  return left.map(item => item?.count)
}

async function twice (bot, slot) {
  const old = ticket(current(bot)), mark = bot.lines.length
  click(bot, old, slot)
  click(bot, old, slot)
  await bot.expect(carry, mark)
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

function checkSaved (bot, expected) {
  const p = bot.saved()
  assert(!p.activeRaid && !p.deployment)
  assert.equal(p.reports.length, 1)
  assert.equal(p.reports[0].map, '试验场')
  assert.equal(p.stats.raids, 1)
  assert.equal(p.stats.extracts, 1)
  assert.equal(p.loadout[36].id, 'pack_3')
  assert.equal(p.loadout[37].id, 'rig_3')
  const stacks = Object.values(p.loadout)
  assert.deepEqual(stacks.map(item => [item.id, item.amount]).sort(), [...expected, ['pack_3', 1], ['rig_3', 1]].sort())
  assert(!stacks.some(item => item.test || item.contents?.length))
  assert.deepEqual([...p.secure, ...p.stash, ...p.mailbox], [])
}

async function exercise (packed, suffixes, peer) {
  const viewers = await Promise.all([
    login(suffixes[0], 'inf', packed, 1), login(suffixes[1], peer, packed), login(suffixes[2], 'inf', packed, 2)
  ])
  const [a, b, c] = viewers
  for (const bot of viewers) bot.chat('/cv queue icons NORMAL')
  await Promise.all(viewers.map(bot => bot.expect('· icons · 小队')))
  const raid = a.saved().activeRaid
  assert(raid && viewers.every(bot => bot.saved().activeRaid === raid))
  for (const bot of viewers) {
    assert.deepEqual(bot.caps, bot === a ? [1] : bot === c ? (packed ? [2, 1] : [1, 2]) : [])
    if (bot.mode !== 'vanilla') await wait(() => bot.phases.includes(2), 'INF in raid')
  }
  if (packed) {
    await wait(() => [a, c].every(bot => bot.hudFrames && hud(bot)?.dot), 'INF interaction dot before search')
    await Promise.all(viewers.map(bot => expectPrompt(bot, '')))
    await Promise.all(viewers.map(bot => expectPrompt(bot, '搜索')))
  }
  const stripStart = viewers.map(bot => bot.strips.length)
  const pending = await Promise.all(viewers.map(search))
  for (const [index, viewer] of viewers.entries()) {
    assert.equal(model(pending[index].slots[0]), icon(viewer, active), 'scan missing before first reveal')
  }
  await views(viewers, [active, hidden, hidden, hidden, hidden])
  const waiting = ticket(current(b))
  click(b, waiting, 0)
  if (packed) {
    await wait(() => viewers.every(hiddenPrompt), 'hide the search prompt while scanning')
    for (const bot of viewers) assert.equal(model(current(bot).slots[0]), icon(bot, active), 'prompt outlasted scan')
  }
  const [tape] = await views(viewers, ['tape', active, hidden, hidden, hidden])
  if (packed) {
    assert.equal(a.bars.size, 0, 'the INF interaction dot should hide while searching')
    for (const [i, bot] of viewers.entries()) {
      assert(hiddenPrompt(bot), `${bot.mode} prompt still visible while searching`)
      const progress = bot.strips.slice(stripStart[i])
      const first = progress.findIndex(s => s.includes('搜索中'))
      assert(first >= 0 && progress.slice(first).every(s => s.trim()) && progress.at(-1).includes('搜索中'),
        `${bot.mode} search progress cleared: ${JSON.stringify(progress)}`)
    }
    console.log('PASS [右键] 搜索 杂物箱 hides without clearing search progress', 'inf', peer)
  }
  assert.equal(current(b).id, waiting.id, 'initial scan should become a result in the same window')
  assert.notEqual(current(b).state, waiting.state)
  const beforeSync = current(b).syncs
  click(b, waiting, 0)
  await wait(() => current(b)?.syncs > beforeSync, 'reject stale initial click')
  assert(!b.lines.some(line => line.includes(carry)))
  await views(viewers, ['tape', active, hidden, hidden, hidden])
  console.log('PASS initial scan, no item disclosures, in-place reveal and stale initial click')
  const early = ticket(current(b))
  click(b, early, 2)
  assert(tape >= 1 && tape <= 3)
  // Only the visible tape can be collected. All viewers must keep searching the same next stack.
  await twice(a, 8)
  await views(viewers, [active, hidden, hidden, hidden])
  const partial = ticket(current(b))
  const hiddenGold = ticket(current(c))
  const [screws] = await views(viewers, ['screws', active, hidden, hidden])
  assert(screws >= 1 && screws <= 3)
  await views(viewers, ['screws', 'quantum_cpu', active, hidden])
  await views(viewers, ['screws', 'quantum_cpu', 'pocket_watch', active])
  // The next reveal and all subsequent redraws must still use v2 after a delayed v1 packet.
  c.advertiseIcons(1)
  const full = loot.slice(1)
  const counts = await views(viewers, full)
  const gold = counts[3]
  assert(gold > 0)
  const page = current(b)
  assert.notEqual(page.id, early.id, 'taking the tape should replace the stale window')
  assert.equal(page.id, partial.id, 'ordinary reveals should update the same window')
  assert.notEqual(page.state, partial.state)
  for (const stale of [early, partial]) {
    const syncs = page.syncs
    click(b, stale, 2)
    await wait(() => page.syncs > syncs, 'stale hidden click resync')
    assert.equal(current(b), page)
    await views(viewers, full)
    assert(!b.lines.some(line => line.includes(carry)))
  }
  const upgraded = current(c)
  assert.equal(upgraded.id, hiddenGold.id)
  assert.notEqual(upgraded.state, hiddenGold.state)
  const syncs = upgraded.syncs
  click(c, hiddenGold, 3)
  await wait(() => upgraded.syncs > syncs, 'v2 stale hidden gold click resync')
  assert.equal(current(c), upgraded)
  assert(!c.lines.some(line => line.includes(carry)))
  assert.deepEqual(await views(viewers, full), counts, 'v2 resync changed shared quantities')
  if (packed) {
    assert(viewers.every(hiddenPrompt), 'fully revealed window must still suppress the prompt')
    await Promise.all(viewers.map(bot => bot.closeWindow(current(bot))))
    // Require a clean, closed-window frame before looking back at the same interaction.
    await Promise.all(viewers.map(bot => expectPrompt(bot, '')))
    await Promise.all(viewers.map(bot => expectPrompt(bot, '打开')))
    const reopened = await Promise.all(viewers.map(search))
    for (const [i, window] of reopened.entries()) {
      assert.deepEqual(window.slots.slice(0, full.length).map(model), full.map(id => icon(viewers[i], id)),
        'reopening must not start another scan')
    }
    assert.deepEqual(await views(viewers, full), counts, 'reopening changed shared quantities')
    await wait(() => viewers.every(hiddenPrompt), 'hide the open prompt on all clients')
    console.log('PASS [右键] 打开 杂物箱 restores the revealed stacks', 'inf', peer)
  }
  await twice(b, 0)
  await views(viewers, ['quantum_cpu', 'pocket_watch', 'gold_bar'])
  await twice(c, 2)
  await views(viewers, ['quantum_cpu', 'pocket_watch'])
  await twice(a, 8)
  await wait(() => viewers.every(bot => !bot.currentWindow), 'empty crate closes for all viewers')
  if (packed) {
    await wait(() => viewers.every(bot => hud(bot)?.text === '箱子已空 · [潜行+右键] 寄放'), 'empty deposit prompt')
    console.log('PASS all viewers see the empty handoff prompt')
  }
  await Promise.all(viewers.map(extract))
  for (const bot of viewers) {
    assert.equal(bot.lines.filter(line => line.includes(carry)).length, bot === a ? 2 : 1)
    assert.deepEqual(bot.caps, bot === a ? [1] : bot === c ? (packed ? [2, 1, 1] : [1, 2, 1]) : [])
    bot.leaving = true
    bot.quit()
  }
  await wait(() => !clients.size, 'logout')
  console.log('PASS', packed ? 'packed' : 'no-pack', 'INF v1 + v2 +', peer, 'shared search, late v1, hidden/partial/full, stale and duplicate clicks')
  return () => {
    checkSaved(a, [['tape', tape], ['quantum_cpu', 1], ['pocket_watch', 1]])
    checkSaved(b, [['screws', screws]])
    checkSaved(c, [['gold_bar', gold]])
    console.log('PASS three extractions and exact stack ownership', { tape, screws, quantum_cpu: 1, pocket_watch: 1, gold_bar: gold })
  }
}

async function run () {
  fs.accessSync(path.join(lib, 'minestom.jar'), fs.constants.R_OK)
  fixtures()
  await start()
  const packed = await exercise(true, 'ABG', 'legacy')
  const plain = await exercise(false, 'CDH', 'vanilla')
  const original = await exercise(true, 'EFI', 'vanilla')
  stopping = true
  child.stdin.write('stop\n')
  await wait(() => closed, 'stop', 30000)
  assert.equal(child.exitCode, 0)
  assert.deepEqual(listener(), [])
  assert(!log.includes(' ERROR '), log.slice(-2000))
  packed()
  plain()
  original()
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, JSON.stringify([...clients].map(bot => [bot.username, bot.mode, [...bot.bars.values()], bot.lines.slice(-6), current(bot) &&
    [ticket(current(bot)), current(bot).slots.slice(0, 9).map(model)]])), log.slice(-2200))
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
