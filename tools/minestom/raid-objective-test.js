// node tools/minestom/raid-objective-test.js [--baseline] after installDist and pack export.
// Vanilla protocol only: inspect a single graphic BossBar title at a time, with no INF handshake.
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
const { simplify } = fromBot('prismarine-nbt')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const parser = fromBot('minecraft-protocol').createDeserializer({ version: '1.21.11', state: 'play', isServer: false })
const { javaGlyphs } = require('./perf/graphic-title')
const atlas = require('../../platform/minestom/src/main/resources/hud/atlas.json')
const dist = path.join(root, process.argv.includes('--baseline') ? 'build/baseline' : 'platform/minestom/build/install/craftov')
const pack = path.join(root, 'build/minestom/pack/craftov.zip')
const host = '127.0.0.1', port = 27930, origin = 27931
const url = `http://${host}:${origin}/craftov-${atlas.sha1}.zip`
const prefix = 'o' + randomBytes(2).toString('hex') // Fit every name in the six-character teammate label.
const bots = new Set()
const faces = ['1_21', '1_22', '1_25']
const glyph = name => String.fromCodePoint(atlas.images[name][0])
const goalIcons = new Map(faces.map((_, i) => [glyph(`panel_raid_goal_${i}`), i]))
const gate = { x: 8.5, y: 65, z: 95.5 }
let server, cwd, failure, closed, stopping, log = ''

function listener (number) {
  const r = spawnSync('lsof', ['-nP', '-a', `-iTCP:${number}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (r.error || r.stderr || ![0, 1].includes(r.status)) throw r.error || Error(r.stderr)
  return r.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

function owned () {
  for (const n of [port, origin]) assert.deepEqual(listener(n), [`p${server.pid}`, `n${host}:${n}`])
}

async function wait (check, label, timeout = 15000) {
  const deadline = Date.now() + timeout
  for (;;) {
    if (failure) throw failure
    if (closed) throw Error('Unexpected server exit')
    const result = check()
    if (result) return result
    if (Date.now() >= deadline) throw Error(`Timeout: ${label}`)
    await sleep(35)
  }
}

async function start () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  for (const n of [port, origin]) assert.deepEqual(listener(n), [])
  const zip = fs.readFileSync(pack)
  assert.equal(createHash('sha1').update(zip).digest('hex'), atlas.sha1)
  cwd = fs.mkdtempSync(path.join(root, 'build/raid-objective-'))
  const content = path.join(cwd, 'content')
  fs.mkdirSync(path.join(content, 'maps'), { recursive: true })
  fs.symlinkSync(path.join(root, 'build/world-content/templates'), path.join(content, 'templates'))
  // Keep the exported terrain. Start outside the permanent exit before it opens, with
  // a separate solo player standing in an unaffordable exit throughout the first round.
  const spawns = [13.5, 62.5, 17.5, 43.5].map(x => ({ ...gate, x, group: x === 43.5 ? 2 : 1, yaw: 180 }))
  const extracts = [
    { ...gate, id: 'home', name: '常驻撤离点', type: 'ALWAYS', opens: 4, radius: 2, seconds: 3 },
    { ...gate, x: 43.5, id: 'fee', name: '渡船', type: 'PAID', radius: 2, seconds: 3, cost: 900000 }
  ]
  fs.writeFileSync(path.join(content, 'maps/proving.yml'), JSON.stringify({ id: 'proving', name: '试验场', spawns, extracts }))
  server = spawn(path.join(dist, 'bin/craftov'), [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
    JAVA_OPTS: '-Djava.awt.headless=true -Dminestom.chunk-view-distance=6', CRAFTOV_AUTH: 'local',
    CRAFTOV_PORT: String(port), CRAFTOV_PACK_PORT: String(origin), CRAFTOV_PACK_FILE: pack, CRAFTOV_CONTENT: content,
    CRAFTOV_MAX_SQUADS: '2', CRAFTOV_WAIT_SECONDS: '3', ...require('./spawn-fixture')
  } })
  server.once('error', e => { failure = e })
  server.once('close', () => { closed = true })
  server.stdin.on('error', e => { failure = e })
  for (const stream of [server.stdout, server.stderr]) stream.setEncoding('utf8').on('data', data => { log += data })
  await wait(() => log.includes(`${host}:${port} maps=[proving]`), 'private server', 45000)
  owned()
  const response = await fetch(url, { redirect: 'error', signal: AbortSignal.timeout(15000) })
  assert.equal(response.status, 200)
  assert(zip.equals(Buffer.from(await response.arrayBuffer())), 'Served ZIP differs from the exported pack')
}

function decode (raw) {
  const title = simplify(parser.parsePacketBuffer(javaGlyphs(raw)).data.params.title)
  const rows = {}
  let icons = '', compass = false
  function visit (node, font) {
    if (Array.isArray(node)) return node.forEach(child => visit(child, font))
    if (typeof node === 'string') {
      if (font === 'betterhud:hud_craftov_hud_image') icons += node
      if (font === 'betterhud:compass_craftov_compass') compass = true
      const face = /^betterhud:hud_craftov_hud_text_(\d+_\d+)_1$/.exec(font)?.[1]
      // The label, instruction and distance have different colours but share one row.
      if (face) rows[face] = (rows[face] || '') + node
    } else if (node && typeof node === 'object') {
      visit(node.text ?? node[''], node.font || font)
      visit(node.extra, node.font || font)
    }
  }
  visit(title)
  const goals = [...icons].filter(c => goalIcons.has(c)).map(c => goalIcons.get(c))
  return { rows, goals, raid: compass && icons.includes(glyph('panel_info')), nav: rows['6_19'] || '' }
}

function noGoal (f) {
  assert.deepEqual(f.goals, [], 'unexpected objective background')
  assert.doesNotMatch(Object.values(f.rows).join('|'), /目标|前往撤离点/)
}

function goal (f, mates, value) {
  assert.equal(f.rows[faces[mates]], `目标 前往撤离点 · ${value}`, JSON.stringify(f.rows))
  assert.deepEqual(f.goals, [mates], 'wrong or duplicate objective background')
  assert.equal(Object.values(f.rows).filter(row => row.includes('前往撤离点')).length, 1)
}

async function login (suffix, tutorialMask = 0) {
  owned()
  const username = prefix + suffix, uuid = nameToMcOfflineUUID(username)
  const file = path.join(cwd, 'minestom-data/players', uuid + '.json')
  fs.mkdirSync(path.dirname(file), { recursive: true })
  fs.writeFileSync(file, JSON.stringify({ uuid, name: username, receivedStarter: true, briefed: true,
    money: 100000, level: 9, tutorialMask, loadout: {}, stash: [] }), { flag: 'wx' })
  const bot = mineflayer.createBot({ host, port, username, version: '1.21.11', auth: 'offline', viewDistance: 6, logErrors: false })
  bots.add(bot)
  const lines = [], live = new Map()
  bot.live = live
  bot.profile = () => JSON.parse(fs.readFileSync(file, 'utf8'))
  bot.current = () => live.size === 1 && live.values().next().value
  bot._client.on('add_resource_pack', p => {
    if (p.url !== url || p.hash !== atlas.sha1) return (failure = Error('Unexpected pack offer'))
    for (const result of [3, 4, 0]) bot._client.write('resource_pack_receive', { uuid: p.uuid, result })
  })
  bot._client.on('packet', (p, meta, raw) => {
    if (meta.name !== 'boss_bar') return
    try {
      if (p.action === 1) return live.delete(p.entityUUID)
      if (!p.title) return
      assert(p.action === 0 || live.has(p.entityUUID), 'stale title after removal')
      const f = { id: p.entityUUID, ...decode(raw) }
      live.set(f.id, f)
      if (!f.raid || !bot.guided || f.nav.includes('暂无可用') || f.rows['1_27']?.includes('余额不足')) noGoal(f)
    } catch (error) { failure ||= error }
  })
  bot.on('messagestr', (text, type) => { if (type !== 'game_info') lines.push(text) })
  bot.on('error', error => { failure = error })
  bot.once('end', () => { if (!stopping) failure ||= Error('Disconnected: ' + username) })
  bot.ask = (command, reply) => {
    const start = lines.length
    bot.chat(command)
    return wait(() => lines.slice(start).some(s => s.includes(reply)), `${username} ${command} -> ${reply}`)
  }
  await wait(() => lines.some(s => s.includes('独立测试档案')) && log.includes(`player=${username} status=SUCCESSFULLY_LOADED`), username)
  return bot
}

async function deploy (team, solo) {
  const players = solo ? [...team, solo] : team
  const queue = '/cv queue proving NORMAL'
  await team[0].ask(queue, '已加入匹配')
  if (solo) await solo.ask(queue + ' solo', '已加入匹配')
  await wait(() => players.every(p => p.current()?.raid), 'all graphic HUDs')
  const raid = team[0].profile().activeRaid
  assert(raid && players.every(p => p.profile().activeRaid === raid))
  await wait(() => team.every(p => p.current().nav.includes('暂无可用撤离点')), 'no eligible exit')
  for (const p of team) noGoal(p.current())
  await wait(() => team.every(p => p.current().nav.includes('常驻撤离点')), 'permanent exit open')
  for (const p of team) {
    const frame = p.current(), { x, y, z } = p.entity.position
    const distance = Math.ceil(Math.hypot(x - gate.x, y - gate.y, z - gate.z)) + 'm'
    assert(frame.nav.includes(` ${distance} `), frame.nav)
    for (const mate of team.filter(m => m !== p)) {
      assert(faces.slice(0, team.length - 1).some(face => frame.rows[face]?.startsWith(mate.username + ' ')), JSON.stringify(frame.rows))
    }
    if (p.guided) goal(frame, team.length - 1, distance)
    else noGoal(frame)
  }
  return raid
}

async function home (bot, command = true) {
  const id = bot.current().id
  if (command) await bot.ask('/cv leave confirm', '已放弃')
  await wait(() => !bot.live.has(id) && !bot.profile().activeRaid, 'remove raid bar')
  await bot.ask('/cv status', '大厅')
  assert([...bot.live.values()].every(f => !f.raid), 'raid bar survived return to lobby')
  bot.guided = false
}

async function exercise () {
  const a = await login('a'), b = await login('b'), c = await login('c', 16), d = await login('d')
  a.guided = d.guided = true
  await b.ask('/cv guide skip', '已跳过')
  assert(b.profile().guideMuted && (c.profile().tutorialMask & 16) && !c.profile().tutorialDone)
  for (const mate of [b, c]) {
    await a.ask(`/party invite ${mate.username}`, '已发出邀请')
    await mate.ask('/party accept', '已加入小队')
  }
  const first = await deploy([a, b, c], d)
  assert(d.current().rows['1_27']?.includes('余额不足'), JSON.stringify(d.current().rows))
  noGoal(d.current())
  console.log('PASS no valid exit, insufficient funds, muted and extracted controls, three-player team', a.current().rows['1_25'])
  await home(d)
  await home(c)
  await wait(() => !a.current().rows['1_22']?.includes(c.username) && !a.current().rows['1_21']?.includes(c.username), 'first departure')
  assert(a.current().rows['1_21'].startsWith(b.username + ' '))
  goal(a.current(), 1, '5m')
  await home(b)
  await wait(() => !a.current().rows['1_21']?.includes(b.username), 'second departure')
  goal(a.current(), 0, '5m')
  const { x, z } = a.entity.position
  await a.look(Math.atan2(x - gate.x, z - gate.z), 0, true)
  a.setControlState('forward', true)
  try { await wait(() => Math.hypot(a.entity.position.x - gate.x, a.entity.position.z - gate.z) < 1, 'walk to exit') } finally { a.clearControlStates() }
  await wait(() => a.current()?.nav.includes('撤离中'), 'extraction countdown')
  goal(a.current(), 0, '到了')
  await home(a, false)
  assert(a.profile().tutorialMask & 16, 'real extraction must mark the guide step')
  console.log('PASS objective moves under one then zero teammates, reaches 到了 and clears on extraction')
  await b.ask('/cv guide start', '已开启')
  b.guided = true
  assert(!b.profile().guideMuted)
  const second = await deploy([a, b, c])
  assert.notEqual(first, second)
  goal(b.current(), 2, '54m')
  console.log('PASS new raid, previously muted player alone gets the objective', b.current().rows['1_25'])
  for (const p of [b, c, a]) await home(p)
}

async function stop () {
  stopping = true
  for (const p of bots) p.quit?.()
  if (server?.pid && !closed) {
    server.stdin.end('stop\n')
    for (let i = 0; !closed && i < 300; i++) await sleep(100)
    if (!closed) { server.kill('SIGKILL'); throw Error('Private shutdown timeout') }
    assert.equal(server.exitCode, 0)
  }
  if (cwd && (!server?.pid || closed)) fs.rmSync(cwd, { recursive: true, force: true })
  for (const n of [port, origin]) assert.deepEqual(listener(n), [])
  assert.doesNotMatch(log, /\bERROR\b|Exception/)
  if (failure) throw failure
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
start().then(exercise).finally(stop).catch(error => {
  process.exitCode = 1
  console.error(error, [...bots].map(p => [p.username, p.current()?.rows]), log.slice(-900))
})
