// node tools/minestom/hand-hud-test.js [--baseline]
// Four clients share a private raid. Check the actual pack and its wire glyphs without rendering.
const assert = require('node:assert/strict')
const { execFileSync, spawn, spawnSync } = require('node:child_process')
const { createHash, randomBytes, randomUUID } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { simplify } = fromBot('prismarine-nbt')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const parser = fromBot('minecraft-protocol').createDeserializer({ version: '1.21.11', state: 'play', isServer: false })
const { javaGlyphs } = require('./perf/graphic-title')
const atlas = require('../../platform/minestom/src/main/resources/hud/atlas.json')
const baseline = process.argv[2] === '--baseline'
const dist = path.join(root, baseline ? 'build/baseline' : 'platform/minestom/build/install/craftov')
const host = '127.0.0.1', port = baseline ? 27952 : 27950, origin = port + 1
const pack = path.join(root, 'build/minestom/pack/craftov.zip')
const url = `http://${host}:${origin}/craftov-${atlas.sha1}.zip`
const prefix = 'H' + randomBytes(3).toString('hex')
const clients = new Set()
const loadouts = { A: [17, 41], B: [5, 23], C: [22, 31], D: [29, 37] }
let server, cwd, failure, stopping, closed, log = ''

const empty = { name: '', remaining: 0, reserve: 0, mode: '', hint: '', tone: 0, progress: 0 }
const utf8 = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true })
function decodeHand (data) {
  assert(data.length >= 14 && data.length <= 384 && data[0] === 1, 'invalid HandFrame header')
  const remaining = data.readInt32BE(1), reserve = data.readInt32BE(5), tone = data[9], progress = data[10]
  assert(remaining >= 0 && reserve >= 0 && tone <= 3 && progress <= 32, 'invalid HandFrame values')
  let pos = 11
  function label (limit) {
    const length = data.readUInt8(pos++)
    assert(pos + length <= data.length, 'truncated HandFrame label')
    const value = utf8.decode(data.subarray(pos, pos + length))
    pos += length
    assert([...value].length <= limit && !/[\p{Cc}§\uFFFD]/u.test(value), 'invalid HandFrame label')
    return value
  }
  const frame = { name: label(32), remaining, reserve, mode: label(8), hint: label(32), tone, progress }
  assert.equal(pos, data.length, 'trailing HandFrame bytes')
  if (!frame.name) assert.deepEqual(frame, empty, 'partial clear')
  return frame
}

// Decode each BossBar title independently. Private-use glyphs only count under the right font.
function readPanel (raw) {
  const title = simplify(parser.parsePacketBuffer(javaGlyphs(raw)).data.params.title)
  const fields = { '1_7': 'name', '2_8': 'remaining', '4_10': 'reserve', '5_11': 'mode', '6_12': 'hint' }
  const panel = { name: '', remaining: '', reserve: '', mode: '', hint: '' }
  let count = 0
  function visit (part, font) {
    if (Array.isArray(part)) return part.forEach(child => visit(child, font))
    if (typeof part === 'string') {
      if (font === 'betterhud:hud_craftov_hud_image') {
        for (const ch of part) if (ch.codePointAt(0) === atlas.images.panel_weapon[0]) count++
      }
      const field = fields[/^betterhud:hud_craftov_hud_text_(\d+_\d+)_1$/.exec(font)?.[1]]
      if (field) panel[field] += part
    } else if (part && typeof part === 'object') {
      visit(part.text ?? part[''], part.font || font)
      visit(part.extra, part.font || font)
    }
  }
  visit(title)
  assert(count <= 1, 'duplicate panel_weapon')
  return count ? panel : null
}

function listener (n) {
  const r = spawnSync('lsof', ['-nP', '-a', `-iTCP:${n}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (r.error || r.stderr || ![0, 1].includes(r.status)) throw r.error || Error(r.stderr)
  return r.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

function owned () {
  for (const n of [port, origin]) assert.deepEqual(listener(n), [`p${server.pid}`, `n${host}:${n}`])
  const r = spawnSync('lsof', ['-a', '-p', String(server.pid), '-d', 'cwd', '-Fn'], { encoding: 'utf8' })
  assert(r.status === 0 && r.stdout.split('\n').includes('n' + cwd), 'wrong server directory')
}

async function wait (check, label, timeout = 15000) {
  const deadline = Date.now() + timeout
  for (;;) {
    if (failure) throw failure
    if (closed) throw Error('Temporary server exited')
    if (check()) return
    if (Date.now() >= deadline) throw Error('Timeout waiting for ' + label)
    await sleep(35)
  }
}

async function start () {
  assert.deepEqual(process.argv.slice(2), baseline ? ['--baseline'] : [])
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  for (const n of [port, origin]) assert.deepEqual(listener(n), [])
  assert.equal(fs.realpathSync(dist), dist)
  assert.equal(fs.realpathSync(path.join(root, 'build')), path.join(root, 'build'))
  const zip = fs.readFileSync(pack)
  assert.equal(createHash('sha1').update(zip).digest('hex'), atlas.sha1, 'pack / atlas mismatch')
  cwd = fs.mkdtempSync(path.join(root, 'build/hand-hud-'))
  // installDist can be rebuilt concurrently. Clone on the same APFS volume.
  const snapshot = path.join(cwd, 'craftov')
  execFileSync('cp', ['-cR', dist, snapshot])
  const launcher = path.join(snapshot, 'bin/craftov')
  assert.equal(fs.realpathSync(launcher), launcher)
  console.log('server SHA-256', createHash('sha256').update(fs.readFileSync(path.join(snapshot, 'lib/minestom.jar'))).digest('hex'))
  const players = path.join(cwd, 'minestom-data/players')
  fs.mkdirSync(players, { recursive: true })
  for (const [suffix, [ammo, amount]] of Object.entries(loadouts)) {
    const name = prefix + suffix, uuid = nameToMcOfflineUUID(name)
    const loadout = {
      0: { id: 'k47', uid: randomUUID(), amount: 1, ammo, ammoType: 'ammo_762_ps' },
      1: { id: 'p18', uid: randomUUID(), amount: 1, ammo: 0, ammoType: 'ammo_9_fmj' },
      3: { id: 'ammo_762_ps', amount }, 4: { id: 'ammo_9_fmj', amount: 13 }
    }
    fs.writeFileSync(path.join(players, uuid + '.json'), JSON.stringify({ uuid, name, receivedStarter: true,
      briefed: true, money: 100000, level: 9, stash: [], loadout }), { flag: 'wx' })
  }
  server = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
    JAVA_OPTS: '-Djava.awt.headless=true -Dminestom.chunk-view-distance=6', CRAFTOV_AUTH: 'local',
    CRAFTOV_PORT: String(port), CRAFTOV_PACK_PORT: String(origin), CRAFTOV_PACK_FILE: pack,
    CRAFTOV_CONTENT: path.join(root, 'build/world-content'), CRAFTOV_MAX_SQUADS: '4',
    CRAFTOV_WAIT_SECONDS: '3', ...require('./spawn-fixture')
  } })
  server.once('error', e => { failure = e })
  server.once('close', () => { closed = true })
  server.stdin.on('error', e => { failure ||= e })
  for (const s of [server.stdout, server.stderr]) s.setEncoding('utf8').on('data', chunk => { log += chunk })
  await wait(() => log.includes(`${host}:${port} maps=`), 'private server', 45000)
  owned()
  const response = await fetch(url, { redirect: 'error', signal: AbortSignal.timeout(15000) })
  assert.equal(response.status, 200)
  assert(zip.equals(Buffer.from(await response.arrayBuffer())), 'served pack differs from the exported ZIP')
  console.log(baseline ? 'baseline' : 'current', host, port, origin, 'pack', atlas.sha1)
}

async function login (suffix, mode) {
  owned()
  const username = prefix + suffix
  const bot = mineflayer.createBot({ host, port, username, auth: 'offline', version: '1.21.11', viewDistance: 5, logErrors: false })
  clients.add(bot)
  const lines = [], live = new Map()
  const send = (key, ...bytes) => bot._client.write('custom_payload', { channel: 'craftov:' + key, data: Buffer.from(bytes) })
  Object.assign(bot, { send, lines, hands: [], phases: [], hudCount: 0, offers: 0, stops: 0, renew: true,
    separate: mode === 'new' && !baseline })
  bot.panel = () => [...live.values()].find(Boolean)
  bot.last = () => bot.hands.at(-1)
  bot.raid = () => lines.find(s => s.includes('行动 #'))?.match(/行动 #\d+/)?.[0]
  bot.ask = async (cmd, reply) => {
    const start = lines.length
    bot.chat(cmd)
    await wait(() => lines.slice(start).some(s => s.includes(reply)), `${username} ${cmd} ${reply}`)
  }
  bot.on('messagestr', (s, type) => { if (type !== 'game_info') lines.push(s) })
  bot.on('error', e => { failure ||= e })
  bot.on('kicked', reason => { failure ||= Error(`${username} kicked ${JSON.stringify(reason)}`) })
  bot.once('end', () => { if (!stopping) failure ||= Error(`${username} disconnected`) })
  bot._client.on('add_resource_pack', p => {
    if (p.url !== url || p.hash !== atlas.sha1) return (failure = Error('Unexpected pack offer'))
    for (const result of [3, 4, 0]) bot._client.write('resource_pack_receive', { uuid: p.uuid, result })
  })
  bot._client.on('packet', (p, meta, raw) => {
    if (meta.name !== 'boss_bar') return
    try {
      if (p.action === 1) return live.delete(p.entityUUID)
      if (!p.title) return
      assert(p.action === 0 || live.has(p.entityUUID), 'title outside BossBar lifetime')
      const panel = readPanel(raw)
      live.set(p.entityUUID, panel)
      assert([...live.values()].filter(Boolean).length <= 1, 'two live hand panels')
      if (bot.separate && !bot.stops) assert(!panel, `${username} received duplicate graphic hand`)
    } catch (e) { failure ||= e }
  })
  bot._client.on('custom_payload', ({ channel, data }) => {
    try {
      if (channel === 'craftov:hello' && mode !== 'vanilla') send('hello', 1)
      if (channel === 'craftov:state') bot.phases.push(data[0])
      if (channel === 'craftov:hud_offer') {
        assert(mode !== 'vanilla' && data.length === 1)
        if (data[0] === 0) { bot.stops++; return }
        assert.equal(data[0], 1)
        bot.offers++
        send('hud_ack', 1)
        send('hud_caps', 2)
        send('condition_caps', 1)
        if (mode === 'new') send('hand_caps', 1)
      }
      if (channel === 'craftov:hud') {
        assert(mode !== 'vanilla' && [2, 3].includes(bot.phases.at(-1)), 'HUD outside raid')
        assert.equal(data[0], 3, 'hand capability must not change HudFrame v3')
        if (++bot.hudCount % 4 === 0 && bot.renew) send('hud_ack', 1)
      }
      if (channel === 'craftov:hand') {
        const frame = decodeHand(data)
        assert(mode === 'new' && !baseline, `${username} received unnegotiated hand data`)
        if (frame.name) {
          assert(bot.separate && !bot.stops && [2, 3].includes(bot.phases.at(-1)), 'stale hand state')
          assert(!bot.panel(), 'native and separate hand panels overlap')
        }
        assert.notDeepEqual(frame, bot.last(), `${username} consecutive duplicate hand frame`)
        bot.hands.push(frame)
      }
    } catch (e) { failure ||= e }
  })
  await wait(() => lines.some(s => s.includes('独立测试档案')) && (mode === 'vanilla' || bot.offers === 1) &&
    log.includes(`player=${username} status=SUCCESSFULLY_LOADED`), username)
  return bot
}

function primary (remaining, reserve) {
  const low = remaining <= 9
  return { name: 'K47 突击步枪', remaining, reserve, mode: '全自动', hint: low ? '弹药不足 [Q] 换弹' : '7.62x39 PS', tone: low ? 1 : 0, progress: 0 }
}
const secondary = { name: 'P18 手枪', remaining: 0, reserve: 13, mode: '单发', hint: '弹匣空 [Q] 换弹', tone: 2, progress: 0 }

async function graphic (bot, expected) {
  await wait(() => bot.panel()?.hint === expected.hint, `${bot.username} panel_weapon ${expected.name}`)
  const { name, remaining, reserve, mode, hint } = expected
  assert.deepEqual(bot.panel(), { name, remaining: String(remaining), reserve: '／' + reserve, mode, hint })
}

async function select (bot, slot, expected) {
  const mark = bot.hands.length
  bot.setQuickBarSlot(slot)
  if (bot.separate) {
    await wait(() => bot.hands.length > mark && bot.last().progress === 0 && bot.last().name === expected.name,
      `${bot.username} hand slot ${slot}`)
    assert.deepEqual(bot.last(), expected)
  } else if (expected.name) await graphic(bot, expected)
  else await wait(() => !bot.panel(), `${bot.username} empty graphic slot`)
}

async function exercise () {
  const a = await login('A', 'new'), b = await login('B', 'new')
  const old = await login('C', 'old'), vanilla = await login('D', 'vanilla')
  await Promise.all([...clients].map(p => p.ask('/cv queue proving NORMAL solo', '已加入匹配')))
  await wait(() => [...clients].every(p => p.raid()) && [a, b, old].every(p => p.hudCount >= 5), 'mixed raid')
  assert.equal(new Set([...clients].map(p => p.raid())).size, 1)
  assert.deepEqual(vanilla.phases, [])
  assert.equal(vanilla.offers, 0)
  for (const [suffix, p] of [['A', a], ['B', b], ['C', old], ['D', vanilla]]) {
    const expected = primary(...loadouts[suffix])
    if (p.separate) assert.deepEqual(p.last(), expected)
    else await graphic(p, expected)
  }
  console.log('PASS packed vanilla and previous v3 retain panel_weapon, new clients use', baseline ? 'old graphics' : 'private hand frames')

  const still = b.hands.length, idle = a.hands.length, live = a.hudCount
  await wait(() => a.hudCount >= live + 6, 'periodic v3 HUD during stable hand')
  assert.equal(a.hands.length, idle, 'unchanged hand resent with regular HUD')
  await select(a, 6, empty)
  await select(a, 1, secondary)
  await select(a, 0, primary(...loadouts.A))
  const mark = a.hands.length
  a._client.write('block_dig', { status: 4, location: { x: 0, y: 0, z: 0 }, face: 1, sequence: 1 })
  const full = primary(30, 28)
  if (baseline) {
    await wait(() => a.panel()?.hint.includes('换弹中'), 'old graphical progress')
    await graphic(a, full)
  } else {
    await wait(() => a.last()?.remaining === 30 && a.last().progress === 0, 'updated counters')
    const progress = a.hands.slice(mark, -1)
    assert(progress.length > 1)
    for (const [i, frame] of progress.entries()) {
      assert.match(frame.hint, /^换弹中 \d+\.\d秒$/)
      assert(frame.progress > 0 && (!i || frame.progress >= progress[i - 1].progress))
      assert.deepEqual(frame, { ...primary(...loadouts.A), hint: frame.hint, tone: 1, progress: frame.progress })
    }
    assert.deepEqual(a.last(), full)
    console.log('PASS progress updates', progress.length, 'frames, counters 17/41 -> 30/28')
  }
  assert.equal(b.hands.length, still, 'another player changed the idle hand')
  if (b.separate) assert.deepEqual(b.last(), primary(...loadouts.B))
  else await graphic(b, primary(...loadouts.B))
  await select(old, 6, empty)
  await select(old, 1, secondary)
  await select(old, 0, primary(...loadouts.C))
  console.log('PASS empty slot, switch, ammo, independent users and stable hand deduplication')

  if (!baseline) {
    b.separate = false
    b.send('hand_caps', 0)
    await graphic(b, primary(...loadouts.B))
    await wait(() => b.last()?.name === '', 'empty hand on downgrade')
    const count = b.hudCount
    await select(b, 1, secondary)
    await wait(() => b.hudCount >= count + 3, 'v3 remains active without hand capability')
    assert.equal(b.stops, 0)
    assert(!a.panel())
    // Expire a live hand lease, including the case where the selected slot stays idle.
    b.separate = true
    b.send('hand_caps', 1)
    await wait(() => b.last()?.name === secondary.name && !b.panel(), 're-enabled hand')
    assert.deepEqual(b.last(), secondary)
    console.log('PASS hand-only downgrade and re-enable while keeping v3')
  }
  b.renew = false
  await wait(() => b.stops === 1, 'missed HUD renewals')
  await graphic(b, baseline ? primary(...loadouts.B) : secondary)
  if (!baseline) assert.deepEqual(b.last(), empty)
  const expired = b.hudCount
  b.send('hud_ack', 1)
  b.send('hud_caps', 2)
  b.send('condition_caps', 1)
  b.send('hand_caps', 1)
  const ongoing = a.hudCount
  await wait(() => a.hudCount >= ongoing + 4, 'independent lease')
  assert.equal(b.hudCount, expired)
  assert.equal(a.stops + old.stops, 0)
  assert(b.panel())
  console.log('PASS lease expiry and late capability messages')

  await Promise.all([...clients].map(p => p.ask('/cv leave confirm', '已放弃')))
  await wait(() => [a, b, old].every(p => p.phases.at(-1) === 0) && [...clients].every(p => !p.panel()), 'lobby cleanup')
  const counts = () => [...clients].map(p => [p.hands.length, p.hudCount])
  const end = counts()
  await sleep(700)
  assert.deepEqual(counts(), end, 'late frames after raid exit')
  if (!baseline) assert.deepEqual(a.last(), empty, 'missing final hand clear')
  assert([...clients].every(p => !p.panel()))
  console.log('PASS no hand panel or updates after exit')
}

async function stop () {
  stopping = true
  for (const p of clients) p.quit()
  if (server?.pid && !closed) {
    server.stdin.end('stop\n')
    for (let i = 0; !closed && i < 300; i++) await sleep(100)
    if (!closed) {
      server.kill('SIGKILL')
      for (let i = 0; !closed && i < 50; i++) await sleep(100)
      failure ||= Error('Private shutdown timeout')
    }
  }
  if (cwd && (!server?.pid || closed)) fs.rmSync(cwd, { recursive: true, force: true })
  for (const n of [port, origin]) assert.deepEqual(listener(n), [])
  if (failure) throw failure
  if (server?.pid) assert.equal(server.exitCode, 0)
  assert.doesNotMatch(log, /\bERROR\b|Exception/)
}

if (require.main === module) {
  for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure ||= Error(signal) })
  start().then(exercise).finally(stop).catch(error => {
    process.exitCode = 1
    console.error(error, [...clients].map(p => [p.username, p.phases, p.hudCount, p.hands.length, p.last(), p.panel(), p.lines.slice(-2)]), log.slice(-1000))
  })
}
