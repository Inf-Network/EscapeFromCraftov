// node tools/minestom/encounter-test.js after :platform:minestom:installDist.
// Two parties and an isolated solo raid on the same map. Read only the profiles this run creates.
// --markers uses the exported atlas, then checks medical clocks and a declined-pack score.
// --reticle runs just the vanilla graphic HUD checks on 127.0.0.1:27281 (simulated pack receipts).
// --down-help checks the INF protocol with both pack replies on a private loopback host.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { createHash, randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const os = require('node:os')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { simplify } = fromBot('prismarine-nbt')
const { watchClocks } = require('./hud-test')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
assert(process.argv.length === 2 || (process.argv.length === 3 && ['--condition', '--markers', '--reticle', '--down-help'].includes(process.argv[2])), 'Use encounter-test.js [--condition|--markers|--reticle|--down-help]')
const markers = process.argv.includes('--markers')
const reticle = process.argv.includes('--reticle')
const downHelp = process.argv.includes('--down-help')
const port = process.argv.includes('--condition') && !['27729', '27713'].includes(process.env.PORT)
  ? 26299 : Number(process.env.PORT || (reticle ? 27281 : downHelp ? 27713 : 26188))
const hash = markers || reticle || downHelp ? createHash('sha1').update(fs.readFileSync(path.join(root, 'build/minestom/pack/craftov.zip'))).digest('hex') : undefined
const modelPack = require('./model-pack')(port, hash)
assert(reticle ? port === 27281 : downHelp ? port === 27713 : [26188, 26273, 26299, 27729, 27713].includes(port))
const condition = port === 26299 || process.argv.includes('--condition')
const prefix = 'enc' + randomBytes(4).toString('hex')
const clients = []
const opened = new WeakSet()
let cwd, child, closed, stopping, failure
let log = ''

async function wait (check, what, timeout = 12000) {
  const deadline = Date.now() + timeout
  while (true) {
    if (failure) throw failure
    if (!stopping && (closed || child.exitCode != null || child.signalCode != null)) throw Error('Minestom exited')
    const result = check()
    if (result) return result
    if (Date.now() >= deadline) throw Error(`Timeout waiting for ${what}`)
    await sleep(25)
  }
}

async function start () {
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(port === 27713 ? path.join(root, 'build') : os.tmpdir(), 'craftov-encounter-'))
  child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, JAVA_OPTS: '-Djava.awt.headless=true',
    ...modelPack.env, ...(downHelp ? { CRAFTOV_PACK_COMPACT_V1_SHA1: hash } : {}),
    LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd, ...require('./spawn-fixture'), CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port),
    CRAFTOV_MAX_SQUADS: '2', CRAFTOV_WAIT_SECONDS: '5', CRAFTOV_CONTENT: path.join(cwd, 'content')
  } })
  child.once('error', error => { failure = error })
  child.stdin.on('error', error => { failure = error })
  child.once('close', () => { closed = true })
  let stdout = ''
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => {
      log = (log + text).slice(-6000)
      if (stream === child.stdout) stdout = (stdout + text).slice(-6000)
    })
  }
  // A port collision must fail before any client connects.
  await wait(() => stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=[proving]`)), 'own practice server', 45000)
}

function message (bot, pattern, from = 0) {
  return wait(() => bot.lines.slice(from).find(line => pattern.test(line)), `${bot.username} ${pattern}`)
}

// Only this atlas face is the personal badge. The chat receipt and other HUD
// rows can contain the same words, and a title can split the label across runs.
function badgeText (node, font, expected = 'betterhud:hud_craftov_hud_text_1_67_1') {
  if (Array.isArray(node)) return node.map(part => badgeText(part, font, expected)).join('')
  if (typeof node === 'string') return font === expected ? node : ''
  if (!node || typeof node !== 'object') return ''
  const face = node.font || font
  return badgeText(node.text ?? node[''], face, expected) + badgeText(node.extra, face, expected)
}

function watchStreak (bot) {
  const state = { live: new Map(), badges: [], sounds: [], receipts: [], current: null }
  const bell = 'block.note_block.bell'
  const bellId = bot.registry.soundsByName[bell].id - 1
  // This fixture only awards player scores. Game sends the receipt from the
  // successful settlement callback before either private presentation packet.
  function confirmed () {
    if (!state.receipts.length && !bot.lines.some(line => line.includes('已击败 '))) failure ??= Error(`${bot.username} feedback before score receipt`)
  }
  bot._client.on('boss_bar', packet => {
    const id = packet.entityUUID
    if (packet.action === 1) return state.live.delete(id)
    if (!packet.title) return
    const title = simplify(packet.title)
    const receipt = [28, 29, 30].map(row => badgeText(title, null, `betterhud:hud_craftov_hud_text_1_${row}_1`))
      .find(line => line.startsWith('已击败 '))
    if (receipt && state.current !== receipt) state.receipts.push(receipt)
    state.current = receipt
    const label = badgeText(title)
    if (!label) return state.live.delete(id)
    // Navigation redraws refresh the same visible badge. Count each appearance once.
    if (state.live.get(id) !== label) {
      confirmed()
      state.badges.push(label)
    }
    state.live.set(id, label)
  })
  function sound ({ sound, soundCategory, volume, pitch }) {
    const key = sound.data?.soundName
    // Raid alerts use the same vanilla bell on the master channel.
    const fallback = soundCategory === 'player' && (sound.soundId === bellId || key === 'minecraft:' + bell)
    if (!fallback && !key?.startsWith('craftov:kill.')) return
    confirmed()
    state.sounds.push([soundCategory, fallback ? bell : key, Math.round(volume * 100), Math.round(pitch * 100)])
  }
  bot._client.on('sound_effect', sound)
  bot._client.on('entity_sound_effect', sound)
  return state
}

function checkStreaks (owner, fallback) {
  for (const bot of clients) {
    const { badges, sounds, live } = bot.streak
    assert.deepEqual(badges, bot === owner ? ['击败'] : [], `${bot.username} badge appearances`)
    const expected = bot === owner ? [['player', 'craftov:kill.1', 100, 100]]
      : bot === fallback ? [['player', 'block.note_block.bell', 65, 95]] : []
    assert.deepEqual(sounds, expected, `${bot.username} streak sounds`)
    assert.equal(live.size, 0, `${bot.username} retained a badge`)
  }
}

async function login (suffix, packed = true, enhanced = false) {
  const username = prefix + suffix
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', username, viewDistance: 'tiny' })
  const modelsReady = packed ? modelPack.attach(bot) : () => bot.declined
  if (!packed) bot._client.once('add_resource_pack', p => {
    bot._client.write('resource_pack_receive', { uuid: p.uuid, result: 1 })
    bot.declined = true
  })
  bot.cues = require('./action-cues')(bot)
  bot.clock = watchClocks(bot, error => { failure ??= error })
  if (enhanced) {
    const reply = (channel, value) => bot._client.write('custom_payload', { channel, data: Buffer.from([value]) })
    bot._client.on('custom_payload', ({ channel, data }) => {
      if (channel === 'craftov:hello' && data[0] === 1) reply(channel, 1)
      if (channel === 'craftov:hud_offer' && data[0] === 1) {
        reply('craftov:hud_ack', 1)
        reply('craftov:hud_caps', 2)
      }
      if (channel === 'craftov:hud' && data[0] === 2) {
        bot.downFlag = Boolean(data[7] & 1)
        reply('craftov:hud_ack', 1)
      }
    })
  }
  if (markers) bot.streak = watchStreak(bot)
  bot.flashes = []
  bot.incoming = 0
  bot._client.on('boss_bar', p => {
    if (p.action === 1) bot.flash = undefined
    if (p.action === 1) bot.prompt = ''
    if (p.title) bot.prompt = modelPack.text(p.title)
    if (!p.title) return
    if (JSON.stringify(p.title).includes('craftov:incoming')) bot.incoming++
    bot.flash = JSON.stringify(p.title).match(/betterhud:popup_craftov_hit(?:_knock|_kill)?_image/)?.[0]
    if (bot.flash) bot.flashes.push(bot.flash)
  })
  clients.push(bot)
  bot.lines = []
  bot.dialogs = []
  if (condition || downHelp) bot._client.on('show_dialog', packet => bot.dialogs.push(simplify(packet.dialog.data)))
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.on('windowOpen', window => opened.add(window))
  bot.on('error', error => { if (!stopping) failure ??= error })
  bot.on('kicked', reason => { if (!stopping) failure ??= Error(`${username} kicked: ${JSON.stringify(reason)}`) })
  bot.once('end', () => {
    bot.ended = true
    if (!stopping) failure ??= Error(`${username} disconnected`)
  })
  bot.ask = (command, pattern) => {
    const from = bot.lines.length
    bot.chat(command)
    return message(bot, pattern, from)
  }
  await message(bot, /独立测试档案/)
  await wait(modelsReady, 'Craftov pack and inventory projection')
  assert.match(bot._client.uuid, /^[a-f0-9-]{36}$/i)
  bot.file = path.join(cwd, 'minestom-data', 'players', bot._client.uuid + '.json')
  return bot
}

function profile (bot) {
  const saved = JSON.parse(fs.readFileSync(bot.file, 'utf8'))
  assert.equal(saved.uuid, bot._client.uuid)
  assert.equal(saved.name, bot.username)
  return saved
}

async function vitals (bot) {
  const line = await bot.ask('/cv vitals', /生命\s*\d+(?:\.\d+)?\s*\/\s*100/)
  const hp = Number(line.match(/生命\s*(\d+(?:\.\d+)?)/)[1])
  assert(hp >= 0 && hp <= 100, line)
  assert.match(line, /倒地|正常/)
  return { hp, down: line.includes('倒地') }
}

async function page (bot, command, title) {
  const start = bot.dialogs.length
  bot.chat(command)
  const menu = await wait(() => bot.dialogs[start], title)
  assert.equal(menu.title.text, title)
  return menu
}

function button (menu, label) {
  const cmd = menu.actions.find(a => a.label === label)?.action.command
  assert(cmd?.startsWith('/cv ui '), `missing ${label}`)
  return cmd
}

async function details (bot, down) {
  const terminal = await page(bot, '/cv', '行动终端')
  const snapshot = await page(bot, button(terminal, '生命状态'), '伤势详情')
  assert.equal(snapshot.exit_action.label, '‹ 返回行动终端')
  assert([snapshot.body].flat().every(row => row.width <= 300))
  const body = JSON.stringify(snapshot.body)
  assert(body.includes(down ? '生命 1/100' : '生命 100/100'), body)
  assert(body.includes(down ? '倒地 · 剩余' : '未倒地'), body)
  assert(body.includes(down ? '本局倒地 1 次' : '本局倒地 0 次'), body)
  assert(body.includes('部位伤势') && body.includes('当前效果') && body.includes('体力'))
  return snapshot
}

async function conditionChecks (bot, other) {
  const first = await details(bot, false)
  const token = button(first, '刷新状态')
  const start = other.dialogs.length
  other.chat(token)
  await vitals(other)
  assert.equal(other.dialogs.length, start, 'another player reused the refresh')
  const second = await page(bot, token, '伤势详情')
  assert.notEqual(button(second, '刷新状态'), token)
  bot.chat(token)
  const terminal = await page(bot, second.exit_action.action.command, '行动终端')
  const hint = await page(bot, button(terminal, '生命状态'), '伤势详情')
  const count = bot.dialogs.length
  assert.equal(await bot.ask('/cv vitals', /^生命 100\/100 · 正常$/), '生命 100/100 · 正常')
  bot.chat(button(hint, '刷新状态'))
  await vitals(bot)
  assert.equal(bot.dialogs.length, count, 'the text command opened or retained a dialog')
  console.log('PASS condition snapshot, owner-only one-shot refresh, return and unchanged text command')
}

const distance = (pos, x, z) => Math.hypot(pos.x - x, pos.z - z)
const inExit = pos => distance(pos, 8.5, 8.5) <= 2 && Math.abs(pos.y - 65) < 4

async function deploy (a, b, c, d) {
  for (const [leader, mate] of [[a, b], [c, d]]) {
    await leader.ask(`/party invite ${mate.username}`, /已发出邀请/)
    await mate.ask('/party accept', /已加入小队/)
  }
  for (const leader of [a, c]) await leader.ask('/cv queue proving NORMAL', /已加入匹配/)
  const roster = await Promise.all([a, b, c, d].map(async (bot, i) => {
    const line = await message(bot, /行动 #\d+ · proving · 小队 \d+/)
    const [, raid, squad] = line.match(/行动 #(\d+) · proving · 小队 (\d+)/)
    assert.equal(Number(squad), i < 2 ? 1 : 2, line)
    await wait(() => bot.entity && distance(bot.entity.position, 8.5, i < 2 ? 13.5 : 3.5) < 0.3, `${bot.username} spawn`)
    bot.start = profile(bot)
    assert(bot.start.activeRaid && bot.start.deployment.raid === bot.start.activeRaid)
    return raid
  }))
  assert.equal(new Set(roster).size, 1)
  assert.equal(new Set(clients.map(bot => bot.start.activeRaid)).size, 1)
  assert.equal(new Set(clients.map(bot => bot.file)).size, 4)
}

// The two squads share their respective spawn blocks. Separate them before any interaction.
async function walk (bot, x, z, entering = false) {
  const pos = bot.entity.position
  const leaving = inExit(pos)
  await bot.look(Math.atan2(pos.x - x, pos.z - z), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => {
      if (!entering && !leaving) assert(!inExit(bot.entity.position), `${bot.username} crossed the exit`)
      return distance(bot.entity.position, x, z) < 0.32
    }, `${bot.username} walking to ${x},${z}`, 5000)
  } finally {
    bot.clearControlStates()
  }
  await sleep(260)
  assert.equal(inExit(bot.entity.position), entering, `${bot.username} at ${bot.entity.position}`)
}

async function nearby (bot, target, limit = 2.95) {
  return wait(() => {
    const other = bot.entities[target.entity.id]
    if (other?.uuid !== target._client.uuid || other.position.distanceTo(target.entity.position) > 0.25) return false
    const range = other.position.distanceTo(bot.entity.position)
    return range > 0.8 && range < limit && other
  }, `${bot.username} next to ${target.username}`, 4000)
}

async function primary (bot, target) {
  const other = await nearby(bot, target)
  await bot.lookAt(target.entity.position.offset(0, 1.3, 0), true)
  // Give the normal movement updates time to deliver the new view direction.
  await sleep(120)
  bot.attack(other)
  await sleep(500)
}

async function protectItem (bot) {
  const bag = () => wait(() => opened.has(bot.currentWindow) && bot.currentWindow, `${bot.username} bag`)
  bot.chat('/cv bag')
  const page = await bag()
  assert(JSON.stringify(page.title).includes('行动背包'))
  assert.equal(page.slots[4]?.componentMap.get('item_model')?.data, 'craftov:medkit_s')
  await bot.clickWindow(4, 0, 0)
  await wait(() => page !== bot.currentWindow, 'bag refreshed after protecting item')
  const refreshed = await bag()
  assert(JSON.stringify(refreshed.title).includes('行动背包'))
  assert(!refreshed.slots[4])
  await bot.closeWindow(refreshed)
  assert.deepEqual(profile(bot).secure, bot.start.secure, 'raid inventory persisted before settlement')
}

function active (bot) {
  const saved = profile(bot)
  assert.equal(saved.activeRaid, bot.start.activeRaid, `${bot.username} left the raid early`)
  assert.equal(saved.deployment.raid, saved.activeRaid)
  assert.equal(saved.stats.deaths ?? 0, 0)
  assert.equal(saved.stats.extracts ?? 0, 0)
}

async function settled (bot, extracted) {
  const saved = await wait(() => {
    const p = profile(bot)
    return !p.activeRaid && !p.deployment && p
  }, `${bot.username} settlement`)
  await wait(() => distance(bot.entity.position, 0.5, 18.5) < 1, `${bot.username} back in lobby`)
  await bot.ask('/cv status', /^大厅$/)
  assert.equal(bot.clock.live.size, 0, `${bot.username} retained a raid bar in the empty lobby`)
  assert.equal(saved.stats.raids, 1)
  assert.equal(saved.stats.extracts ?? 0, extracted ? 1 : 0)
  assert.equal(saved.stats.deaths ?? 0, extracted ? 0 : 1)
  assert.deepEqual(saved.stash, bot.start.stash)
  if (extracted) {
    assert(bot.start.loadout[0].uid)
    assert.equal(saved.loadout[0]?.uid, bot.start.loadout[0].uid, 'wrong player inventory')
    assert.deepEqual(saved.secure, bot.start.secure)
  } else {
    assert.deepEqual(saved.loadout, {})
    // RaidOwnership stamps unstackable items on deployment after the recovery snapshot.
    const protectedItem = { ...bot.start.loadout[4] }
    if (protectedItem.uid == null) {
      const uid = saved.secure.at(-1).uid
      assert.match(uid, /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/)
      assert(!Object.values(bot.start.loadout).some(item => item.uid === uid))
      protectedItem.uid = uid
    }
    assert.deepEqual(saved.secure, [...bot.start.secure, protectedItem])
  }
  bot.result = saved
}

async function extract (bot, x, z) {
  const from = bot.lines.length
  const mark = bot.clock.titles.length
  await walk(bot, x, z, true)
  await message(bot, /撤离成功/, from)
  const frames = bot.clock.titles.slice(mark)
  if (markers && !bot.declined) {
    assert(frames.some(frame => frame.kind === 'extract' && frame.label.includes('撤离中')), 'missing extraction clock')
  } else {
    assert(frames.some(frame => frame.text.includes('撤离中 1秒')), 'missing text extraction countdown')
    assert(frames.every(frame => !frame.kind && !frame.track), 'unexpected graphics on the fallback HUD')
  }
  await settled(bot, true)
}

// A patient gets just the action. The helper keeps their own raid navigation.
function action (bot, kind, label, navigation) {
  return wait(() => {
    const frame = bot.clock.current
    return frame?.kind === kind && frame.label.includes(label) && frame.compass === navigation &&
      frame.info === navigation && frame
  }, `${bot.username} ${kind} ${label} navigation=${navigation}`, 2500)
}

function idleNavigation (bot) {
  return wait(() => {
    const frame = bot.clock.current
    return frame?.compass && frame.info && !frame.track && !frame.kind && !frame.label
  }, `${bot.username} navigation without a pending action`, 2500)
}

async function downAtExit (rival, target) {
  const initial = await vitals(target)
  assert(!initial.down && initial.hp > 0)
  // Use the east lip of the ring. Step back out between pairs of actions so a healthy
  // player cannot finish the three-second hold while we wait for the next cooldown.
  for (let pass = 0; pass < 8; pass++) {
    await walk(target, 9.65, 9.1, true)
    for (let attempt = 0; attempt < 2; attempt++) {
      await primary(rival, target)
      const state = await vitals(target)
      if (pass === 0 && attempt === 0) assert(state.hp < initial.hp, 'opposing player lost no health')
      if (state.down) {
        assert(inExit((await nearby(rival, target)).position), 'downed outside the exit')
        return
      }
    }
    await walk(target, 11.55, 9.5)
  }
  throw Error('No downed state observed')
}

async function rescue (mate, target) {
  const other = await nearby(mate, target, 2.2)
  if (markers) {
    await mate.lookAt(other.position.offset(0, .3, 0), true)
    await wait(() => mate.prompt?.includes('[右键] 救援 ' + target.username), 'available rescue prompt', 3000)
    assert(clients.every(bot => bot === mate || !bot.prompt?.includes('[右键] 救援 ' + target.username)))
  }
  const from = target.lines.length
  await mate.activateEntityAt(other, other.position.offset(0, 0.3, 0))
  if (markers) {
    await wait(() => !mate.prompt?.includes('[右键] 救援 '), 'rescue prompt yields to progress', 2000)
    const helping = () => Promise.all([action(target, 'med', '被救援', false), action(mate, 'med', '救援队友', true)])
    await helping()
    await walk(mate, 11.8, 10.8)
    await Promise.all([action(target, 'downed', '倒地 · 等待队友救援', false), idleNavigation(mate)])
    assert((await vitals(target)).down, 'interrupted rescue revived the patient')
    await walk(mate, 10.65, 10.4)
    const again = await nearby(mate, target, 2.2)
    await mate.activateEntityAt(again, again.position.offset(0, 0.3, 0))
    const [patient, helper] = await helping()
    await wait(() => target.clock.current?.kind === 'med' && target.clock.current.step > patient.step &&
      mate.clock.current?.kind === 'med' && mate.clock.current.step > helper.step, 'both rescue clocks advance', 2500)
    console.log('PASS private rescue prompt appears only before the rescue starts')
  }
  const deadline = Date.now() + 15000
  while (true) {
    const state = await vitals(target)
    if (!state.down) {
      assert(state.hp > 0, 'revived player has no health')
      break
    }
    assert(Date.now() < deadline, 'right-click rescue did not complete')
    await sleep(400)
  }
  active(target)
  if (markers) {
    await Promise.all([idleNavigation(mate), action(target, 'extract', '撤离中', true)])
    assert(![...mate.clock.strips, ...target.clock.strips].some(line => /救援|倒地 · 剩余/.test(line)),
      'duplicate text clock on a matched connection')
    assert.equal(target.clock.strips.filter(line => line === '队友已救起你 · 生命 35/100').length, 1)
    assert(!target.lines.some(line => /次倒地|已被救起/.test(line)))
    console.log('PASS rescue interruption, retry and transition back to extraction')
  } else {
    assert(target.clock.strips.some(line => line.includes('队友正在救援你')))
    assert(mate.clock.strips.some(line => line.includes('正在救援')))
  }
  await message(target, /撤离成功/, from)
  await settled(target, true)
}

async function exercise () {
  const [a, b, c, d] = await Promise.all(['A', 'B', 'C', 'D'].map(suffix => login(suffix)))
  if (markers) checkStreaks()
  await deploy(a, b, c, d)
  const separate = await login('E', false)
  await separate.ask('/cv queue proving NORMAL solo', /行动 #/)
  separate.start = profile(separate)
  assert(separate.start.activeRaid && separate.start.activeRaid !== a.start.activeRaid)
  await wait(() => distance(separate.entity.position, 8.5, 13.5) < 0.3, 'overlapping raid spawn')
  const quiet = clients.slice(0, 4).map(bot => bot.cues())
  await sleep(1000)
  separate.swingArm('right')
  await wait(() => separate.cues().gold === 2, 'solo vanilla marker')
  assert.deepEqual(separate.cues(), { primary: 1, hit: 0, focus: 0, restored: 0, custom: 0, vanilla: 1, gold: 2, cyan: 0 })
  assert.deepEqual(clients.slice(0, 4).map(bot => bot.cues()), quiet)
  const isolated = separate.cues()
  if (condition) await conditionChecks(a, b)
  // A and B approach from the south. C and D start north of the exit.
  await walk(a, 11.55, 13.5)
  await walk(b, 10.65, 10.4)
  await walk(c, 10.55, 3.5)
  const friendly = await vitals(d)
  assert(!friendly.down && friendly.hp > 0)
  await primary(c, d)
  assert.deepEqual(await vitals(d), friendly, 'teammate health changed')
  assert.deepEqual(c.cues(), { primary: 1, hit: 0, focus: 0, restored: 0, custom: 1, vanilla: 0, gold: 2, cyan: 0 })
  assert.equal(c.flashes.length, 0, 'friendly interaction displayed a marker')
  assert(clients.every(bot => bot.incoming === 0), 'spurious incoming arc')
  const observers = [a, b, d].map(bot => bot.cues())
  await walk(c, 11.55, 3.5)
  await walk(c, 11.55, 7.5)
  await walk(a, 11.55, 9.5)
  if (markers) await idleNavigation(a)
  await downAtExit(c, a)
  const feedback = c.cues()
  assert(feedback.hit > 0 && feedback.hit <= feedback.primary - 1, JSON.stringify(feedback))
  assert.equal(feedback.gold, feedback.primary * 2)
  assert.equal(feedback.cyan, markers ? 0 : feedback.hit * 4)
  if (markers) {
    await wait(() => c.flashes.includes('betterhud:popup_craftov_hit_knock_image'), 'knock marker')
    assert(c.flashes.includes('betterhud:popup_craftov_hit_image'))
    assert([a, b, d, separate].every(bot => !bot.flashes.length), 'another player saw the private marker')
    await wait(() => !c.flash, 'marker expiry', 1600)
    assert(!c.flashes.includes('betterhud:popup_craftov_hit_kill_image'))
    assert(a.incoming > 0, 'missing incoming arc')
    assert([b, c, d, separate].every(bot => bot.incoming === 0), 'private arc leaked to another player')
    console.log('PASS incoming arc on the affected connection only')
    console.log('PASS ordinary and down confirmations, expiry and private display')
  } else {
    assert.equal(c.flashes.length, 0)
    assert(clients.every(bot => bot.incoming === 0), 'unknown pack received an arc')
  }
  assert.equal(feedback.custom, feedback.primary + feedback.hit)
  assert.equal(feedback.vanilla, 0)
  assert.deepEqual([a, b, d].map(bot => bot.cues()), observers, 'private feedback leaked to another player')
  console.log('PASS private packed action cues and server-confirmed hit markers', feedback)
  if (markers) {
    await action(a, 'downed', '倒地 · 等待队友救援', false)
    checkStreaks()
  } else {
    await wait(() => a.clock.live.size === 0, 'native progress bar cleared after downing')
    await wait(() => a.clock.strips.some(line => /倒地 · 剩余 \d+ 秒 · 等待队友救援/.test(line)), 'text down countdown')
  }
  assert(!a.lines.some(line => line.includes('次倒地') && line.includes('自救')), 'suggested an absent kit')
  assert.deepEqual(await vitals(d), friendly)
  console.log('PASS same raid, two distinct squads, friendly protection and opposing player downed')

  const before = condition ? await details(a, true) : null
  // A real successful hold by D proves at least one full server-side timer elapsed for A.
  const checkPosition = () => {
    if (!inExit(a.entity.position)) failure ??= Error('Downed player left the exit during the control hold')
  }
  a.on('move', checkPosition)
  const down = a.clock.current
  const downMark = a.clock.titles.length
  try {
    await extract(d, 7.6, 7.6)
  } finally {
    a.off('move', checkPosition)
  }
  if (markers) {
    const later = await action(a, 'downed', '倒地', false)
    assert(later.step < down.step, 'down clock did not count down during the control hold')
    assert(a.clock.titles.slice(downMark).every(f => f.kind === 'downed' && !f.info && !f.compass),
      'navigation or extraction returned while downed')
  }
  assert(inExit((await nearby(b, a)).position), 'teammate sees downed player outside the exit')
  if (condition) {
    const current = await page(a, button(before, '刷新状态'), '伤势详情')
    const seconds = dialog => Number(JSON.stringify(dialog.body).match(/倒地 · 剩余 (\d+) 秒/)[1])
    assert(seconds(current) < seconds(before), 'refresh retained the old timer')
    const terminal = await page(a, current.exit_action.action.command, '行动终端')
    a.chat(terminal.exit_action.action.command)
    assert.equal(await a.ask('/cv vitals', /^生命 1\/100 · 倒地$/), '生命 1/100 · 倒地')
    console.log('PASS downed condition page, advancing countdown, return and unchanged downed status')
  }
  assert((await vitals(a)).down, 'downed player recovered without rescue')
  for (const player of [a, b, c]) active(player)
  await rescue(b, a)
  if (condition) {
    const count = a.dialogs.length
    a.chat(button(before, '刷新状态'))
    await a.ask('/cv vitals', /请在行动中查看状态/)
    assert.equal(a.dialogs.length, count, 'stale raid dialog after settlement')
  }
  console.log('PASS downed player cannot extract, teammate rescue restores extraction')

  // B is now the only remaining member of the first squad. Mark B's secure inventory
  // through the ordinary bag UI, then let the game settle the elimination.
  await protectItem(b)
  await walk(c, 11.55, 8.75)
  if (markers) checkStreaks()
  for (let i = 0; i < 16 && profile(b).activeRaid; i++) await primary(c, b)
  await settled(b, false)
  if (markers) {
    await wait(() => c.flashes.includes('betterhud:popup_craftov_hit_kill_image'), 'confirmed defeat marker')
    assert([a, b, d, separate].every(bot => !bot.flashes.length))
    await wait(() => !c.flash, 'defeat marker expiry', 1600)
    await wait(() => c.streak.badges.length && c.streak.sounds.length, 'confirmed personal defeat badge and chime', 3000)
    assert.deepEqual(c.streak.receipts, [`已击败 ${b.username}`])
    assert.equal(c.lines.filter(line => line.includes(`已击败 ${b.username}`)).length, 0)
    assert(clients.filter(bot => bot !== c).every(bot => !bot.streak.receipts.length), 'score leaked')
    await wait(() => !c.streak.live.size, 'badge expiry before extraction', 4500)
    await idleNavigation(c)
    checkStreaks(c)
    console.log('PASS one personal defeat badge and chime, no login, down or cross-raid feedback')
    console.log('PASS confirmed defeat and clear')
  }
  active(c)
  await extract(c, 9.65, 8.75)
  assert.equal(profile(c).stats.kills, 1, 'exactly one confirmed opposing elimination')
  assert.deepEqual(separate.cues(), isolated, 'feedback crossed raid instances')
  await extract(separate, 8.5, 8.5)
  console.log('PASS unbundled solo miss, no cue leakage between two simultaneous raids on the same map')
  const protectedId = b.result.secure.at(-1).uid
  const copies = clients.flatMap(player => {
    const p = profile(player)
    return [...p.secure, ...p.stash, ...p.mailbox, ...Object.values(p.loadout)]
  }).filter(item => item.uid === protectedId)
  assert.equal(copies.length, 1, 'protected item must remain with its owner exactly once')
  for (const player of clients) assert.deepEqual(profile(player), player.result, `${player.username} settled twice`)
  console.log('PASS three separate extractions, one elimination, protected item retained only by its owner')
  return c
}

async function soloPair (first, second) {
  for (const bot of [first, second]) await bot.ask('/cv queue proving NORMAL solo', /已加入匹配/)
  await Promise.all([first, second].map(async (bot, index) => {
    await message(bot, /行动 #\d+ · proving · 小队/)
    await wait(() => distance(bot.entity.position, 8.5, index ? 3.5 : 13.5) < 0.3, 'solo pair arrival')
    if (bot.declined) await wait(() => bot.clock.current?.text.includes('常驻撤离点'), 'vanilla navigation')
    else await idleNavigation(bot)
    bot.start = profile(bot)
    await walk(bot, 11.55, index ? 3.5 : 13.5)
    await walk(bot, 11.55, index ? 7.5 : 9.5)
  }))
  assert(first.start.activeRaid && first.start.activeRaid === second.start.activeRaid)
}

// Keep the patient's only kit in a rig. The third run also checks an INF helper without
// the pack: there is no vanilla navigation strip to hide a stale rescue countdown.
async function downHelpScenario (prefixKey, packed, rescue = false) {
  const name = prefix + prefixKey + '1'
  const uuid = fromBot('minecraft-protocol/src/datatypes/uuid').nameToMcOfflineUUID(name)
  const loadout = { 37: { id: 'rig_1', amount: 1 }, 9: { id: 'revive_kit', amount: 1 } }
  fs.writeFileSync(path.join(cwd, 'minestom-data/players', uuid + '.json'), JSON.stringify({
    uuid, name, loadout, receivedStarter: true, briefed: true, tutorialDone: true, money: 100000, level: 9
  }), { flag: 'wx' })
  const [patient, mate, other] = await Promise.all([
    login(prefixKey + '1', packed, true), login(prefixKey + '2', !rescue, rescue), login(prefixKey + '3')
  ])
  await patient.ask(`/party invite ${mate.username}`, /已发出邀请/)
  await mate.ask('/party accept', /已加入小队/)
  await patient.ask('/cv queue proving NORMAL', /已加入匹配/)
  await other.ask('/cv queue proving NORMAL solo', /已加入匹配/)
  const group = [patient, mate, other]
  for (const bot of group) await message(bot, /行动 #\d+ · proving · 小队/)
  await wait(() => patient.downFlag === false && (!rescue || mate.downFlag === false), 'live INF HUD frames')
  const raid = profile(patient).activeRaid
  assert(raid && group.every(b => profile(b).activeRaid === raid))
  await Promise.all([patient, other].map(async (bot, i) => {
    await walk(bot, 11.55, i ? 3.5 : 13.5)
    await walk(bot, 11.55, i ? 7.5 : 9.5)
  }))
  for (let i = 0; i < 8 && !(await vitals(patient)).down; i++) await primary(other, patient)
  await wait(() => patient.downFlag === true, 'INF down flag')
  const clock = patient.clock
  const advice = (kind, graphic, plain) => packed ? action(patient, kind, graphic, false)
    : wait(() => clock.strips.at(-1)?.includes(plain), plain, 3000)
  await advice('downed', '倒地 · 求援或自救 /cv revive', '求援或自救 /cv revive')
  if (packed) {
    const terminal = await page(patient, '/cv', '行动终端')
    const dim = require('../../src/main/resources/ui/compact_raid.json').tiles.surrender.dim
    const tile = terminal.body.contents.extra.find(part => part.text === dim)
    assert(tile, 'missing disabled surrender tile')
    assert.equal(tile.hover_event.value, '倒地时无法放弃行动')
    assert(!tile.click_event)
    patient.chat(terminal.exit_action.action.command)
  }
  async function assist () {
    await walk(mate, 11.55, 11.35)
    const body = await nearby(mate, patient, 2.2)
    await mate.activateEntityAt(body, body.position.offset(0, 0.3, 0))
    await advice('med', '被救援', '队友正在救援你')
    if (rescue) await wait(() => mate.clock.strips.at(-1)?.startsWith('正在救援 · '), 'INF helper countdown', 2000)
  }
  await assist()
  await patient.ask('/cv revive', /当前无法自救/)
  if (rescue) {
    await walk(mate, 11.55, 12.85)
    await wait(() => mate.clock.strips.at(-1) === '', 'cancelled helper clock cleared', 1500)
    await advice('downed', '倒地 · 求援或自救 /cv revive', '求援或自救 /cv revive')
    await assist()
    await message(mate, /救援成功/)
    assert.equal(mate.clock.strips.at(-1), '', 'completed helper clock survived rescue')
    assert(!mate.clock.titles.some(f => f.kind))
    await mate.ask('/cv leave confirm', /已放弃/)
  } else {
    await mate.ask('/cv leave confirm', /已放弃/)
    await advice('downed', '倒地 · 自救 /cv revive', '秒 · 自救 /cv revive')
    assert((await vitals(patient)).down)
    if (packed) {
      patient.chat('/cv revive')
      await wait(() => clock.strips.includes('自救成功 · 生命 35/100'), 'packed confirmation')
    } else await patient.ask('/cv revive', /已使用自救注射器/)
  }
  await wait(() => patient.downFlag === false && !clock.current?.kind, 'INF recovered and countdown cleared')
  if (packed) {
    assert(clock.titles.some(f => f.kind === 'med' && f.label.startsWith('自救 · ')))
    assert.deepEqual(clock.strips.filter(line => /救援|自救|倒地 · 剩余/.test(line)), ['自救成功 · 生命 35/100'])
    assert(!patient.lines.some(line => /次倒地|已使用自救注射器|已被救起/.test(line)))
  } else {
    assert.equal(patient.lines.filter(line => /已被救起|已使用自救注射器/.test(line)).length, 1)
    assert.equal(clock.strips.some(line => line.includes('使用自救注射器')), !rescue)
    assert.equal(clock.strips.at(-1), '', 'old recovery timer survived revival')
    assert(!clock.titles.some(f => f.kind))
  }
  for (const bot of [mate, other]) {
    assert(!bot.clock.titles.some(f => f.label.includes('/cv revive')))
    assert(!bot.clock.strips.some(line => line.includes('/cv revive')))
  }
  for (const bot of [patient, other]) await bot.ask('/cv leave confirm', /已放弃/)
  for (const bot of group) {
    await bot.ask('/cv status', /^大厅$/)
    bot.result = profile(bot)
    assert(!bot.result.activeRaid && !bot.result.deployment && !bot.clock.live.size)
  }
  if (rescue) console.log('PASS declined INF helper and patient clocks clear on cancellation, retry and success')
  else console.log('PASS private INF down advice, teammate departure, rig self-recovery and cleanup', packed ? 'packed' : 'declined')
}

async function fallbackStreak (owner) {
  const [target, viewer] = await Promise.all([login('H'), login('I', false)])
  await soloPair(target, viewer)
  await protectItem(target)
  checkStreaks(owner)
  for (let i = 0; i < 16 && profile(target).activeRaid; i++) await primary(viewer, target)
  await settled(target, false)
  await wait(() => viewer.streak.sounds.length, 'private vanilla bell after confirmed score', 3000)
  assert.equal(viewer.lines.filter(line => line.includes(`已击败 ${target.username}`)).length, 1)
  assert.deepEqual(viewer.streak.receipts, [], 'declined pack received a graphic score')
  assert.equal(viewer.flashes.length, 0, 'declined pack received a graphic marker')
  checkStreaks(owner, viewer)
  await extract(viewer, 9.65, 8.75)
  assert.equal(viewer.result.stats.kills, 1)
  console.log('PASS declined pack gets one vanilla bell and no graphical badge')
  return viewer
}

// Keep the original encounter's starter loadouts, single elimination and ownership checks intact.
async function medicalClocks () {
  const name = prefix + 'F'
  const uuid = fromBot('minecraft-protocol/src/datatypes/uuid').nameToMcOfflineUUID(name)
  const loadout = { 4: { id: 'medkit_s', amount: 1 }, 5: { id: 'revive_kit', amount: 1 } }
  fs.writeFileSync(path.join(cwd, 'minestom-data/players', uuid + '.json'), JSON.stringify({
    uuid, name, loadout, receivedStarter: true, briefed: true, tutorialDone: true, money: 100000, level: 9
  }), { flag: 'wx' })
  const [patient, other] = await Promise.all([login('F'), login('G')])
  await soloPair(patient, other)
  for (let attempt = 0; attempt < 8 && !(await vitals(patient)).down; attempt++) await primary(other, patient)
  assert((await vitals(patient)).down)
  await action(patient, 'downed', '倒地 · 自救 /cv revive', false)

  // Switching interrupts a held item. The command retry independently uses the stored injector.
  async function interrupt (slot, label, standing) {
    patient.setQuickBarSlot(slot)
    await vitals(patient)
    patient.activateItem()
    await action(patient, 'med', label, standing)
    patient.setQuickBarSlot(3)
    patient.deactivateItem()
    if (standing) await idleNavigation(patient)
    else await action(patient, 'downed', '倒地 · 自救 /cv revive', false)
    assert.equal(patient.lines.filter(line => line.includes('已使用' + (standing ? '急救包' : '自救注射器'))).length, 0)
  }
  await interrupt(5, '自救', false)
  const start = patient.lines.length
  patient.chat('/cv revive')
  await action(patient, 'med', '自救', false)
  await wait(() => patient.clock.strips.includes('自救成功 · 生命 35/100'), 'solo recovery notice')
  assert(!patient.lines.some(line => /次倒地|已使用自救注射器|已被救起/.test(line)))
  await idleNavigation(patient)
  const revived = await vitals(patient)
  assert(!revived.down && revived.hp > 0)
  await interrupt(4, '使用急救包', true)
  patient.setQuickBarSlot(4)
  await vitals(patient)
  patient.activateItem()
  await action(patient, 'med', '使用急救包', true)
  await message(patient, /已使用急救包/, start)
  patient.deactivateItem()
  await idleNavigation(patient)
  assert((await vitals(patient)).hp > revived.hp)
  assert(!patient.clock.strips.some(line => /倒地 · 剩余|使用急救包|使用自救注射器/.test(line)),
    'interrupted action left a duplicate text clock')
  assert(!other.clock.titles.some(frame => frame.kind), 'private medical progress leaked to another player')
  for (const bot of [patient, other]) {
    await bot.ask('/cv leave confirm', /已放弃/)
    await bot.ask('/cv status', /^大厅$/)
    assert.equal(bot.clock.live.size, 0)
    bot.result = profile(bot)
    assert(!bot.result.activeRaid && !bot.result.deployment)
  }
  console.log('PASS private self-recovery and healing clocks, slot interrupts, retries and cleanup')
}

// Decode each face separately. Other HUD fonts reuse the same private-use code points.
function reticleReader (atlas) {
  const { javaGlyphs } = require('./perf/graphic-title')
  const parser = fromBot('minecraft-protocol').createDeserializer({ version: '1.21.11', state: 'play', isServer: false })
  const frames = new Map(Array.from({ length: 17 }, (_, index) => [atlas.center[`crosshair_${index}`][0], index]))
  const restoring = new Map(Array.from({ length: 32 }, (_, i) => [atlas.images[`reload_bar_left_32_${i + 1}`][0], i + 1]))
  assert.equal(frames.size, 17)
  assert.equal(restoring.size, 32)
  return raw => {
    const title = simplify(parser.parsePacketBuffer(javaGlyphs(raw)).data.params.title)
    const center = []
    const panel = { mode: '', hint: '', count: '', reserve: '', restore: 0 }
    let vitals = false, hand = false
    function visit (node, font) {
      if (Array.isArray(node)) {
        for (const part of node) visit(part, font)
      } else if (typeof node === 'string') {
        if (font === 'betterhud:hud_craftov_hud_text_5_11_1') panel.mode += node
        if (font === 'betterhud:hud_craftov_hud_text_6_12_1') panel.hint += node
        if (font === 'betterhud:hud_craftov_hud_text_2_8_1') panel.count += node
        if (font === 'betterhud:hud_craftov_hud_text_4_10_1') panel.reserve += node
        for (const char of node) {
          const code = char.codePointAt(0)
          if (font === 'betterhud:hud_craftov_crosshair_image' && frames.has(code)) center.push(frames.get(code))
          if (font === 'betterhud:hud_craftov_hud_image') {
            vitals ||= code === atlas.images.panel_vitals[0]
            hand ||= code === atlas.images.panel_weapon[0]
            if (restoring.has(code)) {
              assert.equal(panel.restore, 0, 'overlapping progress glyphs on hand panel')
              panel.restore = restoring.get(code)
            }
          }
        }
      } else if (node && typeof node === 'object') {
        visit(node.text ?? node[''], node.font || font)
        visit(node.extra, node.font || font)
      }
    }
    visit(title)
    assert(center.length <= 1, `Overlapping centre glyphs: ${center}`)
    return { vitals, hand, icon: center[0], ...panel }
  }
}

function checkListener (pid) {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  assert.deepEqual(result.stdout.split('\n').filter(s => /^[pn]/.test(s)), pid ? [`p${pid}`, `n127.0.0.1:${port}`] : [])
}

async function reticleScenario () {
  checkListener(child.pid)
  const atlas = JSON.parse(fs.readFileSync(path.join(root, 'platform/minestom/src/main/resources/hud/atlas.json'), 'utf8'))
  assert.equal(hash, atlas.sha1, 'Use the matching HUD atlas and exported pack')
  const read = reticleReader(atlas)
  const bot = await login('R')
  const titles = [], active = new Set(), removed = []
  bot._client.on('packet', (packet, meta, raw) => {
    if (meta.name !== 'boss_bar') return
    const id = packet.entityUUID
    if (packet.action === 0) active.add(id)
    if (packet.action === 1) {
      active.delete(id)
      removed.push(id)
    }
    if (!packet.title) return
    try {
      const frame = read(raw)
      if (frame.vitals || frame.icon !== undefined) {
        assert(active.has(id) && !removed.includes(id), 'graphic title outside the live HUD lifetime')
        titles.push({ id, ...frame })
      }
    } catch (error) { failure ||= error }
  })
  const current = () => titles.at(-1)
  const regular = f => f?.vitals && f.hand && f.icon >= 0 && f.icon < 16
  const dot = f => f?.vitals && !f.hand && f.icon === 16 && !f.mode && !f.hint && !f.count && !f.reserve && !f.restore
  async function select (slot, expected) {
    const mark = titles.length
    bot.setQuickBarSlot(slot)
    await wait(() => titles.length > mark && expected(current()), `new reticle on slot ${slot}`)
  }
  await bot.ask('/cv queue proving NORMAL solo', /行动 #/)
  bot.setQuickBarSlot(0)
  await wait(() => regular(current()), 'ordinary graphic on the primary slot')
  const id = current().id
  assert(id && active.has(id))
  const mode = label => wait(() => regular(current()) && current().mode === label, `hand panel mode ${label}`)
  await mode('全自动')
  await select(8, dot)
  await select(1, regular)
  await mode('单发')
  await select(3, dot)
  await select(0, regular)
  await mode('全自动')
  await sleep(800)
  assert(regular(current()))
  const initial = current()
  assert.equal(initial.mode, '全自动')
  assert.match(initial.count, /^[1-9]\d*$/)
  assert.match(initial.reserve, /^／[1-9]\d*$/)
  assert(initial.hint && !/弹药不足|弹匣空|换弹中|拔枪中/.test(initial.hint), initial.hint)
  const idle = current().icon
  console.log('PASS vanilla graphic HUD, primary -> dot -> secondary -> dot -> primary, idle frame', idle)

  async function changedAndRestored (mark, what) {
    const changed = await wait(() => titles.slice(mark).find(f => regular(f) && f.icon > idle), what + ' expands')
    await wait(() => regular(current()) && current().icon === idle, what + ' returns to idle')
    assert(titles.slice(mark).every(regular), what + ' must not switch to the dot or hide the graphic')
    console.log('PASS', what, 'centre frames', idle, '->', changed.icon, '->', idle)
  }
  // Walk across the practice platform, keeping clear of the automatic exit and the rear wall.
  await bot.look(0, 0, true)
  const start = bot.entity.position.clone()
  const moving = titles.length
  bot.setControlState('left', true)
  try {
    const dx = await wait(() => {
      const distance = Math.abs(bot.entity.position.x - start.x)
      return distance > 1 && distance
    }, 'lateral displacement over one block', 1800)
    console.log('PASS lateral displacement', dx.toFixed(2), 'blocks')
    await wait(() => titles.length > moving && regular(current()) && current().icon > idle,
      'centre sprite changes during confirmed movement', 1000)
  } finally { bot.clearControlStates() }
  await changedAndRestored(moving, 'movement')
  await sleep(600)
  assert.equal(current().icon, idle)
  const action = titles.length
  let later
  for (let i = 0; i < 8; i++) {
    if (i === 4) later = titles.length
    bot.swingArm('right')
    await sleep(120)
  }
  await changedAndRestored(action, 'repeated input')
  assert(titles.slice(later).some(f => f.icon > idle), 'only the first input changed the centre graphic')

  // Read the server's counter, since multiple inputs may belong to the same game tick.
  for (let i = 0; i < Number(initial.count) * 3 && current().count !== '0'; i++) {
    if (failure) throw failure
    bot.swingArm('right')
    await sleep(150)
  }
  const empty = current()
  assert(regular(empty))
  assert.equal(empty.count, '0', 'starter counter never reached zero')
  assert.equal(empty.reserve, initial.reserve)
  assert.match(empty.hint, /^弹匣空/)
  const threshold = Math.max(1, Math.floor(Number(initial.count) * 0.3))
  const atCount = n => titles.slice(action).find(f => regular(f) && f.count === String(n) && f.reserve === initial.reserve)
  assert.equal(atCount(threshold + 1)?.hint, initial.hint, 'early warning above the low counter boundary')
  for (const n of [threshold, 1]) assert.match(atCount(n)?.hint ?? '', /^弹药不足/, `missing low hint at ${n}`)
  await select(3, dot)
  await select(0, regular)
  await wait(() => current().count === '0' && current().hint === empty.hint, 'empty hint after switching back')

  const mark = titles.length
  const { Vec3 } = fromBot('vec3')
  bot._client.write('block_dig', { status: 4, location: new Vec3(0, 0, 0), face: 1, sequence: 1 })
  await wait(() => titles.slice(mark).some(f => f.restore), 'hand progress glyph')
  await wait(() => regular(current()) && !current().restore && current().count === initial.count &&
    current().mode === initial.mode && current().hint === initial.hint, 'ordinary hand panel after countdown')
  const progress = titles.slice(mark).filter(f => f.restore)
  const seconds = progress.map((f, index) => {
    assert(f.hand && f.count === '0' && f.reserve === initial.reserve, 'counters changed before progress ended')
    const match = f.hint.match(/^换弹中 (\d+\.\d)秒$/)
    assert(match, `missing hand countdown: ${f.hint}`)
    assert(Number(match[1]) > 0 && (!index || f.restore >= progress[index - 1].restore), 'invalid progress frame')
    return Number(match[1])
  })
  assert(seconds.every((s, i) => !i || s <= seconds[i - 1]), 'hand countdown increased')
  assert(progress.at(-1).restore > progress[0].restore && seconds.at(-1) < seconds[0], 'static hand countdown')
  assert.equal(current().reserve, '／' + (Number(initial.reserve.slice(1)) - Number(initial.count)))
  console.log('PASS hand modes, low and empty hints, timed progress and restored counters')
  await select(8, dot)
  assert(titles.every(f => f.icon !== 16 || dot(f)), 'stale hand panel on interaction dot')
  assert(titles.every(f => f.id === id), 'unexpected replacement HUD')
  const leaving = titles.length
  await bot.ask('/cv leave confirm', /已放弃/)
  await bot.ask('/cv status', /大厅/)
  await wait(() => removed.includes(id) && !active.has(id), 'graphic HUD removed on exit')
  const cleared = titles.length
  await sleep(1100)
  assert.equal(titles.length, cleared, 'graphic HUD returned in the lobby')
  assert.ifError(failure)
  assert.equal(removed.filter(bar => bar === id).length, 1)
  assert.equal(active.size, 0)
  assert(titles.slice(leaving).every(dot), 'stale ordinary reticle during departure')
  bot.result = profile(bot)
  assert(!bot.result.activeRaid && !bot.result.deployment)
  console.log('PASS interaction dot cleared with its HUD on return to lobby')
}

async function run () {
  if (markers || downHelp) assert.equal(hash, require('../../platform/minestom/src/main/resources/hud/atlas.json').sha1)
  if (reticle || port === 27713) {
    assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
    checkListener()
  }
  await start()
  if (port === 27713) checkListener(child.pid)
  let owner, fallback
  if (downHelp) {
    await downHelpScenario('P', true)
    await downHelpScenario('U', false)
    await downHelpScenario('R', false, true)
  } else if (reticle) await reticleScenario()
  else owner = await exercise()
  if (markers) {
    await medicalClocks()
    fallback = await fallbackStreak(owner)
  }
  stopping = true
  for (const bot of clients) bot.quit()
  await wait(() => clients.every(bot => bot.ended), 'logout')
  child.stdin.end('stop\n')
  await wait(() => closed, 'clean shutdown', 30000)
  assert.equal(child.exitCode, 0)
  if (markers) checkStreaks(owner, fallback)
  if (reticle || port === 27713) checkListener()
  for (const bot of clients) assert.deepEqual(profile(bot), bot.result, 'shutdown changed a settled profile')
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, clients.map(bot => [bot.username, bot.entity?.position, bot.clock.current, bot.lines.slice(-12)]), log)
}).finally(async () => {
  stopping = true
  for (const bot of clients) if (!bot.ended) bot.quit()
  if (child && !closed) {
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
