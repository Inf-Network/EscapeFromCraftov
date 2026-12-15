// Run one isolated leg. Paired legs share only the random name prefix and read-only seed files.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { createHash, randomBytes } = require('node:crypto')
const { createRequire } = require('node:module')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const [target, tag = randomBytes(5).toString('hex'), mode = 'measure'] = process.argv.slice(2)
assert(['paper', 'minestom'].includes(target) && /^[0-9a-f]{10}$/.test(tag) && ['smoke', 'measure'].includes(mode))
assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
const paper = target === 'paper'
const host = '127.0.0.1'
const port = paper ? 26434 : 26435
const exec = (cmd, ...args) => execFileSync(cmd, args, { cwd: root, encoding: 'utf8', timeout: 30000 }).trim()
const text = file => fs.readFileSync(file, 'utf8')
const sha = file => createHash('sha256').update(fs.readFileSync(file)).digest('hex')
const round = n => Math.round(n * 100) / 100
const seed = path.join(root, 'build/paired-paper')
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib')
const graphics = process.env.PAIRED_GRAPHICS === '1'
const zip = graphics ? path.join(root, 'build/minestom/pack/craftov.zip')
  : path.join(seed, 'plugins/CraftEngine/generated/resource_pack.zip')
const listen = ['-nP', '-a', '-iTCP:26434,26435', '-sTCP:LISTEN', '-Fpn']
assert.equal(spawnSync('lsof', listen).status, 1, 'Need both loopback ports free')
for (const file of [seed, lib, zip]) assert.equal(fs.realpathSync(file), file)
assert(!fs.readdirSync(path.join(seed, 'plugins/Craftov/data/players')).length, 'Use an unused, stopped Paper seed')
const java = exec('java', '--version').split('\n')[0]
assert.match(java, /\b25[ .]/)
const packHash = createHash('sha1').update(fs.readFileSync(zip)).digest('hex')
let titleLayers
if (graphics) {
  const manifest = path.join(root, 'platform/minestom/src/main/resources/hud/atlas.json')
  const atlas = JSON.parse(text(manifest))
  assert.equal(packHash, atlas.sha1, 'Use the current exported ZIP for both engines')
  const { javaGlyphs, detector } = require('./graphic-title')
  const inspect = detector(atlas)
  const parser = fromBot('minecraft-protocol').createDeserializer({ version: '1.21.11', state: 'play', isServer: false })
  const { simplify } = fromBot('prismarine-nbt')
  titleLayers = raw => inspect(simplify(parser.parsePacketBuffer(javaGlyphs(raw)).data.params.title))
}
let graphicStart = null
const graphicDuration = mode === 'smoke' ? 4000 : 30000
const names = Array.from({ length: 8 }, (_, i) => `pb${tag}${i}`)
const cwd = fs.mkdtempSync(path.join(root, 'build/paired-' + target + '-'))
const content = path.join(cwd, 'content')
const jvm = ['-Djava.awt.headless=true', '-Xms512m', '-Xmx4096m', '-XX:+UseG1GC']
const env = { PATH: process.env.PATH, LANG: 'en_US.UTF-8' }
const terrain = createHash('sha256')
const files = []
for (const name of ['craftov_lobby', ...['proving', 'rustport', 'chiyuan', 'training'].map(id => 'craftov_tpl_' + id)]) {
  const region = path.join(seed, name, 'region')
  const chunks = fs.readdirSync(region).filter(f => /^r\.-?\d+\.-?\d+\.mca$/.test(f)).sort()
  assert(chunks.length, name)
  for (const f of chunks) files.push([path.join(name, 'region', f), path.join('templates', name, 'region', f)])
}
for (const map of ['proving', 'rustport', 'chiyuan', 'training']) files.push([`plugins/Craftov/maps/${map}.yml`, `maps/${map}.yml`])
for (const [file, out] of files) {
  const source = path.join(seed, file)
  assert.equal(fs.realpathSync(source), source)
  terrain.update(out).update('\0').update(sha(source))
  if (!paper) {
    const dest = path.join(content, out)
    fs.mkdirSync(path.dirname(dest), { recursive: true })
    fs.copyFileSync(source, dest)
  }
}
const report = { target, mode, tag, build: exec('git', 'rev-parse', 'HEAD'), java, jvm,
  os: exec('uname', '-smr'), node: process.version, mineflayer: fromBot('mineflayer/package.json').version,
  packHash, terrain: terrain.digest('hex'), terrainFiles: files.length, pack: sha(zip), phases: {} }
let args
if (paper) {
  // Clone only this benchmark's offline bootstrap. No player accounts or permissions are reused.
  exec('cp', '-cR', seed + '/.', cwd)
  if (graphics) {
    // CraftEngine serves the hosted copy. Keep both test files in sync in the disposable clone.
    for (const file of ['generated/resource_pack.zip', 'cache/hosted/default/resource_pack.zip']) {
      const dest = path.join(cwd, 'plugins/CraftEngine', file)
      assert.equal(fs.realpathSync(dest), dest)
      assert.equal(fs.statSync(dest).nlink, 1)
      fs.copyFileSync(zip, dest)
      assert.equal(sha(dest), report.pack)
    }
  }
  const props = text(path.join(cwd, 'server.properties'))
  for (const line of ['server-ip=127.0.0.1', 'server-port=26434', 'online-mode=false', 'white-list=true',
    'enable-rcon=false', 'enable-query=false', 'view-distance=6', 'simulation-distance=6']) {
    assert(props.split('\n').includes(line), line)
  }
  fs.writeFileSync(path.join(cwd, 'whitelist.json'), JSON.stringify(names.map(name => ({ name, uuid: nameToMcOfflineUUID(name) }))))
  const plugin = path.join(cwd, 'plugins/Craftov.jar')
  assert.equal(sha(plugin), sha(path.join(root, 'build/libs/Craftov-1.0.0.jar')))
  report.jars = Object.fromEntries(['paper.jar', 'plugins/Craftov.jar', 'plugins/BetterHud.jar', 'plugins/CraftEngine.jar']
    .map(f => [f, sha(path.join(cwd, f))]))
  args = ['-Dterminal.jline=false', '-Dterminal.ansi=false', '-jar', 'paper.jar', '--nogui', '--port', String(port)]
} else {
  Object.assign(env, { CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '3',
    CRAFTOV_CONTENT: content, CRAFTOV_PACK_FILE: zip, CRAFTOV_PACK_PORT: '26434' })
  report.jars = Object.fromEntries(fs.readdirSync(lib).filter(f => f.endsWith('.jar')).sort().map(f => [f, sha(path.join(lib, f))]))
  args = ['-Dminestom.chunk-view-distance=6', '-cp', lib + '/*', 'net.infnetwork.snowball.craftov.minestom.Server']
}
const probes = process.env.PAIRED_PROBES
if (probes) {
  assert.equal(path.dirname(fs.realpathSync(probes)), path.join(root, 'build'))
  const jar = path.join(probes, paper ? 'PairedTicks.jar' : 'MinestomTicks.jar')
  report.probe = sha(jar)
  report.windows = {}
  report.inputs = []
  env.HOME = env.TMPDIR = cwd
  if (paper) {
    fs.copyFileSync(jar, path.join(cwd, 'plugins/PairedTicks.jar'), fs.constants.COPYFILE_EXCL)
  } else {
    args = ['-Dminestom.chunk-view-distance=6', '-cp', `${jar}:${lib}/*`, 'bench.MinestomTicks']
  }
  args.unshift(`-Dpaired.tag=${tag}`)
}
const bots = []
const started = performance.now()
const hostArgs = [...jvm, ...args]
// Reuse a fully provisioned seed. No update checks may reach an external host.
const child = probes
  ? spawn('/usr/bin/sandbox-exec', ['-p', '(version 1)(allow default)(deny network-outbound (remote ip "*:*"))', '/usr/bin/java', ...hostArgs], { cwd, env })
  : spawn('java', hostArgs, { cwd, env })
console.log(cwd)
const log = fs.createWriteStream(path.join(cwd, 'host.log'))
let output = '', failure, stopping = false
for (const stream of [child.stdout, child.stderr]) stream.on('data', data => { log.write(data); output += data })
child.stdin.on('error', e => { failure ||= e })
child.on('error', e => { failure ||= e })
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
const running = () => child.exitCode == null && !child.signalCode
function live () {
  if (failure) throw failure
  if (!running()) throw Error('Server exited: ' + output.slice(-600))
}
async function wait (fn, reason, ms = 30000) {
  const end = performance.now() + ms
  for (;;) {
    live()
    if (fn()) return
    if (performance.now() > end) throw Error('Timeout: ' + reason)
    await sleep(50)
  }
}
function verify (count) {
  live()
  const listeners = exec('lsof', ...listen).split('\n')
  assert.deepEqual(listeners.filter(s => s.startsWith('p')), ['p' + child.pid])
  assert.deepEqual(listeners.filter(s => s.startsWith('n')).sort(), (paper ? [26434] : [26434, 26435]).map(p => `n${host}:${p}`))
  assert(exec('lsof', '-a', '-p', child.pid, '-d', 'cwd', '-Fn').split('\n').includes('n' + cwd))
  const sockets = exec('lsof', '-nP', '-a', '-p', child.pid, `-iTCP:${port}`, '-Fn').split('\n')
  assert.equal(sockets.filter(s => s.startsWith(`n${host}:${port}->`)).length, count)
}
function sample (start) {
  live()
  const [rss, time] = exec('ps', '-p', child.pid, '-o', 'rss=,time=').split(/\s+/)
  const cpu = time.split(':').reduce((v, s) => v * 60 + Number(s), 0)
  assert(Number(rss) > 0 && Number.isFinite(cpu))
  return [round(performance.now() - start), Number(rss), round(cpu)]
}
async function login (username) {
  const bot = mineflayer.createBot({ host, port, username, version: '1.21.11', auth: 'offline', viewDistance: 6,
    plugins: { resource_pack: false }, logErrors: false })
  bots.push(bot)
  bot.lines = []
  bot.packs = []
  if (graphics) {
    bot.graphicFrames = { titles: 0, panels: 0, reticles: 0 }
    bot.graphicWindows = [0, 0, 0]
    bot._client.on('packet', (packet, meta, raw) => {
      if (graphicStart === null || meta.name !== 'boss_bar' || !packet.title) return
      const elapsed = performance.now() - graphicStart
      if (elapsed < 0 || elapsed >= graphicDuration) return
      try {
        const { panels, reticle } = titleLayers(raw)
        bot.graphicFrames.titles++
        if (panels) bot.graphicFrames.panels++
        if (reticle) bot.graphicFrames.reticles++
        if (panels && reticle) bot.graphicWindows[Math.floor(elapsed * 3 / graphicDuration)]++
      } catch (error) { failure ||= error }
    })
  }
  bot.on('messagestr', (s, type) => { if (type !== 'game_info') bot.lines.push(s) })
  for (const ev of ['kicked', 'end', 'error']) bot.on(ev, e => { if (!stopping) failure ||= Error(`${username} ${ev} ${JSON.stringify(e)}`) })
  bot._client.on('add_resource_pack', p => {
    bot.packs.push(p.hash)
    for (const result of [3, 4, 0]) bot._client.write('resource_pack_receive', { uuid: p.uuid, result })
  })
  for (const event of ['login', 'respawn']) bot._client.on(event, p => { bot.dimension = p.worldState?.name })
  bot.once('spawn', () => { bot.born = true })
  await wait(() => bot.born, 'spawn ' + username)
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  bot.file = path.join(cwd, paper ? 'plugins/Craftov/data/players' : 'minestom-data/players', bot._client.uuid + '.json')
}
function atHome (bot) {
  const { x, y, z } = bot.entity.position
  return Math.hypot(x - .5, y - 65, z - 18.5) < 3 && (!paper || bot.dimension.endsWith('craftov_lobby'))
}
function landed (bot) {
  const { x, y, z } = bot.entity.position
  return Math.abs(y - 65) < 1.5 && Math.abs(z - 95.5) < 5 && x > 7 && x < 112 &&
    (paper ? bot.dimension.includes('craftov_raid_') && bot.game.gameMode === 'adventure'
      : bot.lines.some(line => /行动 #\d+ · proving · 小队/.test(line)))
}
function roster () {
  const groups = new Map()
  const keys = []
  for (const bot of bots) {
    const { activeRaid, deployment: d } = JSON.parse(text(bot.file))
    assert(activeRaid && d && activeRaid === d.raid && !d.training, 'Expected a persisted raid')
    assert.equal(d.map, paper ? '试验场' : 'proving')
    assert.equal(d.tier, paper ? '常规' : 'NORMAL')
    keys.push(activeRaid)
    if (!groups.has(activeRaid)) groups.set(activeRaid, [])
    groups.get(activeRaid).push(bot.username)
  }
  assert.deepEqual([...groups.values()].map(g => g.length), [4, 4])
  if (probes) {
    if (report.raidKeys) assert.deepEqual(keys, report.raidKeys)
    else report.raidKeys = keys
  }
  return [...groups.values()]
}
async function phase (name, seconds) {
  const moving = name === 'raid'
  const check = () => assert(bots.every(b => {
    if (!moving) return atHome(b)
    const { x, y, z } = b.entity.position
    return b.dimension === b.raidWorld && b.game.gameMode === 'adventure' && x > 0 && x < 119 && y > 62 && y < 72 && z > 0 && z < 103
  }), name + ' position')
  verify(bots.length)
  check()
  const start = performance.now()
  if (graphics && moving) graphicStart = start
  const points = [sample(start)]
  if (probes) report.windows[name] = [Date.now()]
  const origins = bots.map(b => b.entity.position.clone())
  const peak = bots.map(() => 0)
  for (let i = 0; i < seconds * 2; i++) {
    if (probes && moving) report.inputs.push([Date.now(), i % 2 === 0 ? 'forward' : 'back'])
    if (moving) for (const bot of bots) {
      bot.setControlState('forward', i % 2 === 0)
      bot.setControlState('back', i % 2 === 1)
    }
    await sleep(Math.max(1, start + 500 * (i + 1) - performance.now()))
    live()
    check()
    bots.forEach((b, j) => { peak[j] = Math.max(peak[j], b.entity.position.distanceTo(origins[j])) })
    if (i % 2) points.push(sample(start))
  }
  if (probes) report.windows[name].push(Date.now())
  for (const bot of bots) bot.clearControlStates()
  verify(bots.length)
  if (moving) {
    assert(peak.every(n => n > .5), 'Expected movement from every client')
    report.maxDisplacement = peak.map(round)
    assert.deepEqual(roster(), report.groups)
  }
  report.phases[name] = points
  console.error(target, name, points[0], points.at(-1))
}
async function run () {
  await wait(() => output.includes('Done ('), 'startup', 120000)
  report.readyMs = round(performance.now() - started)
  if (paper) {
    report.paperVersion = output.match(/This server is running Paper version ([^\n]+)/)?.[1]
    assert(report.paperVersion && output.includes('Craftov enabled:') && output.includes('BetterHud detected:'))
  }
  const smoke = mode === 'smoke'
  await sleep(smoke ? 8000 : 15000)
  report.startUtc = new Date().toISOString()
  await phase('empty', smoke ? 2 : 10)
  for (const name of names) { await login(name); await sleep(550) }
  await wait(() => bots.every(bot => atHome(bot) && bot.packs.length), 'lobby and packs')
  await sleep(smoke ? 2000 : 10000)
  for (const bot of bots) bot.chat('/cv guide skip')
  await sleep(1500)
  for (const b of bots) assert.deepEqual(b.packs, [packHash])
  report.lobby = bots.map(b => ({ pos: b.entity.position.toArray().map(round), dimension: b.dimension, packs: b.packs }))
  await phase('lobby', smoke ? 3 : 30)
  const start = performance.now()
  const initial = sample(start)
  if (probes) report.windows.launch = [Date.now()]
  for (const bot of bots) bot.chat('/cv queue proving NORMAL SOLO false false')
  await wait(() => bots.every(landed), 'two full raids', 60000)
  report.launch = [initial, sample(start)]
  if (probes) report.windows.launch.push(Date.now())
  await sleep(smoke ? 1500 : 5000)
  report.groups = roster()
  for (const b of bots) {
    b.raidWorld = b.dimension
    await b.look(-Math.PI / 2, 0, true)
  }
  report.entered = bots.map(b => ({ pos: b.entity.position.toArray().map(round), dimension: b.dimension, mode: b.game.gameMode }))
  report.preMoveWarnings = (output.match(/moved too quickly/g) || []).length
  await phase('raid', smoke ? 4 : 30)
  graphicStart = null
  if (graphics) {
    report.graphicFrames = bots.map(bot => bot.graphicFrames)
    report.graphicWindows = bots.map(bot => bot.graphicWindows)
    console.error('Graphic windows', target, JSON.stringify(report.graphicWindows))
    assert(report.graphicWindows.every(w => w.every(n => n > 0)), 'Missing graphics in one movement interval')
    console.error('HUD', target, JSON.stringify(report.graphicFrames))
    for (const frames of report.graphicFrames) {
      assert(frames.panels > 0 && frames.reticles > 0, 'Missing panel or reticle traffic in the movement window')
    }
  }
  report.moveWarnings = (output.match(/moved too quickly/g) || []).length - report.preMoveWarnings
  report.finalPositions = bots.map(b => b.entity.position.toArray().map(round))
  report.finishedUtc = new Date().toISOString()
  if (probes) await sleep(300) // The trace must include ticks on both sides of every window.
}
async function stop () {
  stopping = true
  if (running()) child.stdin.write('stop\n')
  for (let i = 0; running() && i < 600; i++) await sleep(100)
  if (running()) child.kill('SIGKILL')
  for (const bot of bots) bot.quit()
  assert.equal(child.exitCode, 0, 'Server failed to stop cleanly')
  assert(output.includes(paper ? 'All dimensions are saved' : 'stopped successfully'), 'Missing clean shutdown')
  assert.equal(spawnSync('lsof', listen).status, 1, 'Port still in use')
  // Offline Paper attempts these lookups even with online-mode=false. Keep the exact
  // diagnostics in the evidence and reject all unrelated server errors as before.
  const blocked = /^\[\d\d:\d\d:\d\d ERROR\]: (?:Failed to request yggdrasil public key|\[PaperVersionFetcher\] Error while parsing version(?: list)?|\*\*\* Error obtaining version information! Cannot fetch version info \*\*\*)$/
  if (probes && paper) report.blockedLookups = []
  for (const line of output.split('\n')) {
    if (probes && paper && blocked.test(line)) report.blockedLookups.push(line)
    else assert(!/\bERROR\b|Exception in thread/.test(line), 'Server error: ' + line)
  }
}
run().catch(error => {
  process.exitCode = 1
  console.error(error, bots.map(b => [b.dimension, b.game.gameMode, b.entity?.position, b.packs, b.lines.slice(-3)]).slice(0, 2))
}).then(stop).then(() => {
  if (probes && !process.exitCode) report.trace = sha(path.join(cwd, 'paired-ticks.bin'))
  if (!process.exitCode) fs.writeFileSync(path.join(cwd, 'record.json'), JSON.stringify(report, null, 2) + '\n')
}).catch(error => { console.error(error); process.exitCode = 1 }).finally(() => log.end(() => {
  // The closed Mineflayer connections can retain idle timers after the JVM is gone.
  if (probes && !running() && !process.exitCode) process.exit(0)
}))
