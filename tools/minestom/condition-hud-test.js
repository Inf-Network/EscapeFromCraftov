// node tools/minestom/condition-hud-test.js [--baseline]
// Compare the same four wire clients on the local installDist or the pre-v3 distribution.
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
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const baseline = process.argv[2] === '--baseline'
assert.deepEqual(process.argv.slice(2), baseline ? ['--baseline'] : [])
const dist = path.join(root, baseline ? 'build/baseline' : 'platform/minestom/build/install/craftov')
const host = '127.0.0.1', port = baseline ? 27944 : 27942, origin = port + 1
const pack = path.join(root, 'build/minestom/pack/craftov.zip')
const packHash = createHash('sha1').update(fs.readFileSync(pack)).digest('hex')
const prefix = 'H' + randomBytes(3).toString('hex')
const clients = new Set()
let server, cwd, failure, closed, stopping, log = ''

// Follow HudFrame.encode in order. A version byte alone cannot establish compatibility.
function decode (data) {
  assert(data.length <= 1024)
  let pos = 0
  const byte = () => data.readUInt8(pos++)
  function int () { const value = data.readInt32BE(pos); pos += 4; return value }
  function short () { const value = data.readUInt16BE(pos); pos += 2; return value }
  function text (limit = 32) {
    const size = byte(), end = pos + size
    assert(end <= data.length, 'truncated label')
    const value = data.toString('utf8', pos, end)
    pos = end
    assert([...value].length <= limit && !/[\p{Cc}§\uFFFD]/u.test(value), 'invalid label')
    return value
  }
  const version = byte(), ticks = int(), hp = byte(), stamina = byte(), flags = byte()
  const left = int(), total = int(), x = int(), y = int(), z = int(), squad = int()
  assert([1, 2, 3].includes(version) && ticks >= 0 && hp <= 100 && stamina <= 100 && flags <= 15)
  assert(left >= 0 && left <= total && (left === 0) === (total === 0) && squad > 0)
  const map = text(), exit = text(), bearing = text(), hint = text(), compass = text()
  const count = byte()
  assert(count <= 2)
  const mates = Array.from({ length: count }, () => text())
  const frame = { version, ticks, hp, stamina, flags, left, total, x, y, z, squad, map, exit, bearing, hint, compass, mates }
  if (version >= 2) {
    const operator = text(8), skill = text(8), cooldown = short(), duration = short()
    const health = mates.map(byte)
    assert(cooldown <= duration && health.every(n => n <= 100 || n === 254 || n === 255))
    frame.detail = { operator, skill, cooldown, duration, health }
    if (version === 3) {
      const durability = () => { const n = byte(); assert(n === 255 || n <= 100); return n === 255 ? -1 : n }
      const helmet = durability(), armor = durability(), headGrade = byte(), bodyGrade = byte()
      const bleeding = byte(), heavyBleeding = byte(), fractures = byte(), painkiller = byte()
      assert((bleeding | heavyBleeding | fractures) < 128 && painkiller <= 1)
      frame.detail.condition = { helmet, armor, headGrade, bodyGrade, bleeding, heavyBleeding, fractures, painkiller: !!painkiller }
    }
  }
  assert.equal(pos, data.length, `trailing v${version} bytes`)
  return frame
}

function listener (n) {
  const r = spawnSync('lsof', ['-nP', '-a', `-iTCP:${n}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (r.error || r.stderr || ![0, 1].includes(r.status)) throw r.error || Error(r.stderr)
  return r.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

function owned () {
  for (const n of [port, origin]) assert.deepEqual(listener(n), [`p${server.pid}`, `n${host}:${n}`])
}

async function wait (check, label, timeout = 15000) {
  const deadline = Date.now() + timeout
  for (;;) {
    if (failure) throw failure
    if (closed) throw Error('Temporary server exited')
    if (check()) return
    if (Date.now() >= deadline) throw Error('Timeout waiting for ' + label)
    await sleep(40)
  }
}

async function start () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  for (const n of [port, origin]) assert.deepEqual(listener(n), [])
  const launcher = path.join(dist, 'bin/craftov')
  assert.equal(fs.realpathSync(launcher), launcher)
  cwd = fs.mkdtempSync(path.join(root, 'build/condition-hud-'))
  // Only one player has gear. The two distinct percentages also detect swapped bytes.
  const players = path.join(cwd, 'minestom-data/players')
  fs.mkdirSync(players, { recursive: true })
  for (const suffix of 'ABCD') {
    const username = prefix + suffix, uuid = nameToMcOfflineUUID(username)
    const loadout = suffix === 'A' ? {
      39: { id: 'helmet_2', amount: 1, dura: 10.5 }, 38: { id: 'armor_3', amount: 1, dura: 50 }
    } : {}
    fs.writeFileSync(path.join(players, uuid + '.json'), JSON.stringify({ uuid, name: username, receivedStarter: true,
      briefed: true, money: 100000, level: 9, stash: [], loadout }), { flag: 'wx' })
  }
  server = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
    JAVA_OPTS: '-Djava.awt.headless=true -Dminestom.chunk-view-distance=6', CRAFTOV_AUTH: 'local',
    CRAFTOV_PORT: String(port), CRAFTOV_PACK_PORT: String(origin), CRAFTOV_PACK_FILE: pack,
    CRAFTOV_CONTENT: path.join(root, 'build/world-content'), CRAFTOV_STATUS_PANEL: 'true',
    CRAFTOV_MAX_SQUADS: '3', CRAFTOV_WAIT_SECONDS: '3', ...require('./spawn-fixture')
  } })
  server.once('error', e => { failure = e })
  server.once('close', () => { closed = true })
  server.stdin.on('error', e => { failure ||= e })
  for (const s of [server.stdout, server.stderr]) s.setEncoding('utf8').on('data', chunk => { log += chunk })
  await wait(() => log.includes(`${host}:${port} maps=`), 'private server', 45000)
  owned()
  console.log(baseline ? 'baseline' : 'current', host, port, origin)
}

async function login (suffix, version) {
  owned()
  const username = prefix + suffix
  const bot = mineflayer.createBot({ host, port, username, auth: 'offline', version: '1.21.11', viewDistance: 5, logErrors: false })
  clients.add(bot)
  const lines = [], bars = new Set()
  const send = (channel, ...bytes) => bot._client.write('custom_payload', { channel: 'craftov:' + channel, data: Buffer.from(bytes) })
  const expected = baseline ? Math.min(version, 2) : version
  Object.assign(bot, { send, lines, samples: [], phases: [], offers: 0, stops: 0, renew: true, bars, panel: false })
  bot.last = () => bot.samples.at(-1)
  bot.native = () => bars.size === 1 && bot.panel
  bot.raid = () => lines.find(s => s.includes('行动 #'))?.match(/行动 #\d+/)?.[0]
  bot.ask = async (cmd, reply) => {
    const start = lines.length
    bot.chat(cmd)
    await wait(() => lines.slice(start).some(s => s.includes(reply)), `${username} ${cmd} ${reply}`)
  }
  bot.on('messagestr', (s, type) => { if (type !== 'game_info') lines.push(s) })
  bot.on('error', e => { failure ||= e })
  bot.on('kicked', reason => { failure ||= Error(`${username} kicked ${JSON.stringify(reason)}`) })
  bot.once('end', () => { if (!stopping && !bot.leaving) failure ||= Error(`${username} disconnected`) })
  bot._client.on('add_resource_pack', ({ uuid, url, hash }) => {
    if (hash !== packHash || url !== `http://${host}:${origin}/craftov-${packHash}.zip`) return (failure = Error('Unexpected pack'))
    bot._client.write('resource_pack_receive', { uuid, result: 1 })
  })
  bot._client.on('boss_bar', p => {
    if (p.action === 0) bars.add(p.entityUUID)
    if (p.action === 1) bars.delete(p.entityUUID)
  })
  bot._client.on('scoreboard_objective', p => { if (p.name === 'craftov_status') bot.panel = p.action !== 1 })
  bot._client.on('custom_payload', ({ channel, data }) => {
    try {
      if (channel === 'craftov:hello' && version) send('hello', 1)
      if (channel === 'craftov:state') bot.phases.push(data[0])
      if (channel === 'craftov:hud_offer') {
        assert(version && data.length === 1)
        if (data[0] === 0) { bot.stops++; return }
        assert.equal(data[0], 1)
        bot.offers++
        send('hud_ack', 1)
        if (version >= 2) send('hud_caps', 2)
        if (version === 3) send('condition_caps', 1)
      }
      if (channel !== 'craftov:hud') return
      assert(version && [2, 3].includes(bot.phases.at(-1)), 'HUD outside confirmed raid')
      const frame = decode(data)
      // At a mid-raid opt-in a v2 packet may already be in flight. Never regress after v3.
      const upgrading = bot.requestedCondition && !baseline
      if (!upgrading || frame.version !== 2 || bot.last()?.version === 3) {
        assert.equal(frame.version, upgrading ? 3 : expected, `${username} wrong HUD version`)
      }
      assert.equal(frame.map, '试验场')
      if (frame.detail) {
        assert.equal(frame.detail.operator, '掠影')
        assert.equal(frame.detail.skill, '掠步')
      }
      bot.samples.push(frame)
      if (bot.renew && bot.samples.length % 4 === 0) send('hud_ack', 1)
    } catch (e) { failure ||= e }
  })
  await wait(() => lines.some(s => s.includes('独立测试档案')) && (!version || bot.offers > 0), username)
  return bot
}

async function exercise () {
  const current = await login('A', 3), detailed = await login('B', 2)
  const legacy = await login('C', 1), vanilla = await login('D', 0)
  await current.ask(`/party invite ${detailed.username}`, '已发出邀请')
  await detailed.ask('/party accept', '已加入小队')
  const queue = '/cv queue proving NORMAL'
  await Promise.all([current.ask(queue, '已加入匹配'), legacy.ask(queue + ' solo', '已加入匹配'), vanilla.ask(queue + ' solo', '已加入匹配')])
  const enhanced = [current, detailed, legacy]
  await wait(() => [...clients].every(b => b.raid()) && vanilla.native() && enhanced.every(b => b.samples.length >= 6), 'four mixed clients')
  assert.equal(new Set([...clients].map(b => b.raid())).size, 1)
  assert.equal(vanilla.offers, 0)
  assert.deepEqual(vanilla.phases, [])
  for (const b of enhanced) {
    assert(!b.panel && !b.bars.size && b.offers === 1 && !b.stops)
    assert(b.last().ticks < b.samples[0].ticks)
  }
  assert.deepEqual(legacy.last().mates, [])
  for (const [b, mate] of [[current, detailed], [detailed, current]]) {
    assert.deepEqual(b.last().mates.map(s => s.split(' ')[0]), [mate.username])
    assert.deepEqual(b.last().detail.health, [100])
  }
  if (!baseline) {
    const expected = { helmet: 35, armor: 63, headGrade: 2, bodyGrade: 3, bleeding: 0, heavyBleeding: 0, fractures: 0, painkiller: false }
    for (const frame of current.samples) assert.deepEqual(frame.detail.condition, expected)
    console.log('PASS v3 equipped condition', current.last().detail.condition)
  }
  console.log('PASS vanilla native HUD and requested v1/v2/v3 received', legacy.last().version, detailed.last().version, current.last().version)

  // Neither a missing v2 opt-in nor a malformed extension can enable the tail.
  legacy.send('condition_caps', 1)
  detailed.send('condition_caps', 1, 0)
  const marks = enhanced.map(b => b.samples.length)
  await wait(() => enhanced.every((b, i) => b.samples.length >= marks[i] + 5), 'renewals and negative capability controls')
  current.leaving = true
  current.quit()
  await wait(() => detailed.last().detail.health[0] === 255 && detailed.last().mates[0].includes('断线'), 'offline teammate')
  const again = await login('A', 2)
  await wait(() => again.samples.length >= 5 && detailed.last().detail.health[0] === 100, 'same-name v2 reconnect')
  assert.equal(again.last().squad, detailed.last().squad)
  assert(again.last().mates[0].startsWith(detailed.username + ' '))
  assert(!again.bars.size && !again.panel)
  console.log('PASS renewals, invalid capabilities, disconnected teammate and v2 reconnect without inherited condition')

  // Upgrade the other teammate in place. Empty slots must not inherit A's equipment.
  const before = detailed.samples.length
  detailed.requestedCondition = true
  detailed.send('condition_caps', 1)
  await wait(() => detailed.samples.length >= before + 5 && detailed.last().version === (baseline ? 2 : 3), 'late opt-in')
  if (!baseline) {
    assert.deepEqual(detailed.last().detail.condition, { helmet: -1, armor: -1, headGrade: 0, bodyGrade: 0,
      bleeding: 0, heavyBleeding: 0, fractures: 0, painkiller: false })
    console.log('PASS empty slots and no condition leakage between teammates')
  }

  legacy.renew = false
  await wait(() => legacy.stops === 1 && legacy.native(), 'native fallback after missed renewals')
  const end = legacy.samples.length, live = again.samples.length
  legacy.send('hud_ack', 1)
  legacy.send('hud_caps', 2)
  legacy.send('condition_caps', 1)
  await wait(() => again.samples.length >= live + 4, 'independent live HUD')
  assert.equal(legacy.samples.length, end)
  assert(legacy.native() && vanilla.native() && !again.stops && !detailed.stops)
  console.log('PASS timeout restores native HUD and late capabilities do not revive the lease')

  const online = [again, detailed, legacy, vanilla]
  await Promise.all(online.map(b => b.ask('/cv leave confirm', '已放弃')))
  await wait(() => online.every(b => !b.bars.size && !b.panel && (b === vanilla || b.phases.at(-1) === 0)), 'lobby HUD cleanup')
  const counts = online.map(b => b.samples.length)
  await sleep(650)
  assert.deepEqual(online.map(b => b.samples.length), counts)
  assert(online.every(b => !b.bars.size && !b.panel))
  assert.equal(vanilla.samples.length, 0)
  console.log('PASS no stale HUD, BossBar or status panel after leaving')
}

async function stop () {
  stopping = true
  for (const b of clients) if (!b.leaving) b.quit()
  if (server?.pid && !closed) {
    server.stdin.end('stop\n')
    for (let i = 0; !closed && i < 300; i++) await sleep(100)
    if (!closed) { server.kill('SIGKILL'); throw Error('Private shutdown timeout') }
  }
  if (cwd && (!server?.pid || closed)) fs.rmSync(cwd, { recursive: true, force: true })
  for (const n of [port, origin]) assert.deepEqual(listener(n), [])
  if (failure) throw failure
  if (server?.pid) assert.equal(server.exitCode, 0)
  assert.doesNotMatch(log, /\bERROR\b|Exception/)
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure ||= Error(signal) })
start().then(exercise).finally(stop).catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(b => [b.username, b.phases, b.samples.length, b.last()?.version, b.lines.slice(-3)]), log.slice(-1000))
})
