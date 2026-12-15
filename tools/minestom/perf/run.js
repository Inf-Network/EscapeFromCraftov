// One isolated JVM per run. Keep the same probe and workload for both builds.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { spawn, execFileSync, spawnSync } = require('node:child_process')
const { randomBytes, createHash } = require('node:crypto')
const { createRequire } = require('node:module')
const { createInterface } = require('node:readline')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../../..')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const { memoryMap, verify } = require('./memory-map')
const memory = process.argv[2] === 'memory' ? memoryMap(process.argv.slice(3)) : null
const label = memory ? memory.mode : process.argv[2]
const soak = label === 'soak'
const schedulerTrial = process.env.SCHEDULER_TRIAL === '1'
const pacing = !!memory || schedulerTrial || process.env.PACING === '1'
const seed = memory ? '96488' : process.env.SPAWN_SEED
if (pacing) assert(!soak && !(schedulerTrial && process.env.HEAP_TRIAL) && /^-?\d+$/.test(seed || ''), 'PACING requires a numeric SPAWN_SEED')
const port = memory ? memory.port : Number(process.env.PORT || (soak ? 26215 : 26190))
const { text } = require('../model-pack')(port)
const rounds = soak ? Number(process.argv[3] || 41) : 3
const checkAdmission = soak || process.env.CHECK_ADMISSION === '1'
if (soak) {
  assert.equal(port, 26215, 'Use PORT=26215 for soak')
  assert(Number.isInteger(rounds) && rounds >= 2 && rounds <= 60, 'Expected 2..60 rounds')
  assert(!process.env.PROFILE && !process.env.HEAP_TRIAL, 'Run soak separately from profiling and heap trials')
} else if (!memory) assert(['before', 'after'].includes(label) && [26190, 26191, 26215, 26216, 26985].includes(port), 'Usage: [PORT=26190|26191|26215|26216|26985] node tools/minestom/perf/run.js before|after')
assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
const heapTrial = !!memory || process.env.HEAP_TRIAL === '1'
const heapPacing = heapTrial && pacing
if (heapPacing && !memory) assert(!checkAdmission && !process.env.PROFILE && port === (label === 'before' ? 26215 : 26216))
const control = process.env.ROTATION_CONTROL === '1'
if (process.env.ROTATION_CONTROL) assert(control && memory, 'ROTATION_CONTROL=1 requires memory mode')
const lib = path.join(root, control ? 'build/control-lib' : !schedulerTrial && !heapTrial && label === 'before' ? 'build/baseline-lib' : 'platform/minestom/build/install/craftov/lib')
const content = path.join(root, 'build/world-content')
const jar = path.join(lib, 'minestom.jar')
for (const file of [jar, content]) assert.equal(fs.realpathSync(file), file)
for (const id of ['proving', 'rustport', 'chiyuan']) assert(fs.existsSync(path.join(content, 'maps', id + '.yml')))
const cwd = fs.mkdtempSync(path.join(root, 'build/raid-' + label + '-'))
if (memory) console.log(`MEMORY_TRIAL_DIR ${cwd}`)
const exec = (cmd, ...args) => execFileSync(cmd, args, { cwd, encoding: 'utf8', timeout: 15000 }).trim()
const classpath = `${cwd}:${lib}/*`
const sources = ['RaidProbe.java']
if (memory?.guards) sources.push('GuardProbe.java')
if (memory?.mode === 'rotation') sources.push('RotationProbe.java')
exec('javac', '-cp', classpath, '-d', cwd, ...sources.map(name => path.join(__dirname, name)))
const listen = ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn']
assert.equal(spawnSync('lsof', listen).status, 1, 'Port in use')
const tag = 'load' + randomBytes(4).toString('hex')
const pocketValue = Number(exec('java', '-Djava.awt.headless=true', '-cp', classpath, path.join(__dirname, 'SeedProfiles.java'), tag, String(rounds)))
assert(pocketValue >= 250000)
// For the heap experiment use the same build and staging settings on both sides.
const jvm = heapTrial || soak
  ? ['-Djava.awt.headless=true', '-Dminestom.chunk-view-distance=6', label !== 'after' ? '-Xms128m' : '-Xms64m', '-Xmx1024m', '-XX:+UseG1GC']
  : ['-Djava.awt.headless=true', '-Xms256m', '-Xmx1536m', '-XX:+UseG1GC']
if (soak) jvm.push('-Dcraftov.soak=true')
if (pacing) jvm.push('-Dcraftov.pacingProbe=true')
if (heapPacing) jvm.push('-Xlog:gc:file=gc.log')
if (memory) jvm.push(...memory.flags)
if (schedulerTrial) {
  // Both arms opt in so the control also exercises the precedence of the stock override.
  jvm.push('-Dcraftov.paced-tick-scheduler=true')
  if (label === 'before') jvm.push('-Dcraftov.stock-tick-scheduler=true')
}
if (process.env.PROFILE) {
  const settings = process.env.PROFILE === '1' ? 'profile' : fs.realpathSync(process.env.PROFILE)
  jvm.push(`-XX:StartFlightRecording=settings=${settings},filename=sample.jfr,dumponexit=true`)
}
const report = { label, checkAdmission, pocketValue, jar: createHash('sha256').update(fs.readFileSync(jar)).digest('hex'), jvm, phases: [] }
if (control) report.rotationControl = true
if (pacing) Object.assign(report, { spawnSeed: seed, java: exec('java', '--version').split('\n')[0], node: process.version })
if (heapPacing) {
  const digest = createHash('sha256')
  for (const dir of [lib, content]) {
    for (const file of fs.readdirSync(dir, { recursive: true }).sort()) {
      const full = path.join(dir, file)
      if (fs.statSync(full).isFile()) digest.update(file).update('\0').update(fs.readFileSync(full))
    }
  }
  Object.assign(report, { inputs: digest.digest('hex'), os: exec('uname', '-smr'), settlements: [], rss: {} })
}
if (soak) {
  const digest = createHash('sha256')
  for (const file of fs.readdirSync(content, { recursive: true }).sort()) {
    const full = path.join(content, file)
    if (fs.statSync(full).isFile()) digest.update(file).update('\0').update(fs.readFileSync(full))
  }
  Object.assign(report, { rounds, content: digest.digest('hex'), commit: exec('git', 'rev-parse', 'HEAD'),
    java: exec('java', '--version').split('\n')[0], os: exec('uname', '-smr'), node: process.version, rss: [] })
}
const child = spawn('java', [...jvm, '-cp', classpath, 'RaidProbe'], {
  cwd, env: { PATH: process.env.PATH, LANG: 'en_US.UTF-8', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port),
    CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_CONTENT: content, ...(pacing ? { CRAFTOV_LOCAL_SPAWN_SEED: seed } : {}) }
})
console.log(cwd, child.pid)
const log = fs.createWriteStream(path.join(cwd, 'server.log'))
child.stderr.pipe(log, { end: false })
child.stdout.pipe(log, { end: false })
const bots = []
const ticks = []
const raids = new Map()
const visibleGuards = new Set()
const guards = memory?.guards ? { server: [], packets: [], events: [] } : null
let markerUpdates = 0
let emptyConfirmations = 0
let ready, failure
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
child.on('error', error => { failure = error })
child.stdin.on('error', error => { failure = error })
createInterface({ input: child.stdout }).on('line', line => {
  if (guards && line.startsWith('guard ')) guards.server.push([ticks.length, ...line.split(' ').slice(1)])
  const [kind, id, time, clock] = line.split(' ')
  if (line.includes('在线 8 · 活动对局 0 · 保留席位 0')) emptyConfirmations++
  if (schedulerTrial && line.startsWith('Craftov tick scheduler=')) {
    report.scheduler = line.match(/^Craftov tick scheduler=(stock|paced) tps=20$/)?.[1]
  }
  if (kind === 'probe') ready = true
  if (kind === 'Done') report.startupMs = Math.round(Number(line.match(/\(([\d.]+)s\)/)[1]) * 1000)
  if (kind === 'tick') ticks.push(line.split(' ').slice(1).map(Number))
  if (kind === 'open') raids.set(id, { start: Number(time), arrivals: [] })
  if (kind === 'spawn') {
    const raid = raids.get(id)
    raid.arrivals.push(Number(time) - raid.start)
    raid.night = Number(clock) === 18000
  }
  if (kind === 'close') raids.delete(id)
})
function live () {
  if (failure) throw failure
  if (child.exitCode !== null || child.signalCode) throw Error('Server exited')
}
async function wait (fn, what) {
  const end = performance.now() + 25000
  while (true) {
    live()
    if (fn()) return
    if (performance.now() > end) throw Error(`Timeout: ${what}, ${ticks.at(-1)}`)
    await sleep(25)
  }
}
const round = n => Math.round(n * 100) / 100
const average = values => values.reduce((a, b) => a + b, 0) / values.length
function sample () {
  const [rss, time] = exec('ps', '-p', child.pid, '-o', 'rss=,time=').split(/\s+/)
  return { t: performance.now(), rss: Number(rss) / 1024, cpu: time.split(':').reduce((a, b) => a * 60 + Number(b), 0) }
}
async function phase (name, seconds, count, moving = false) {
  const start = ticks.length
  markerUpdates = 0
  const rows = [soak ? { t: performance.now() } : sample()]
  for (let i = 0; i < seconds * 2; i++) {
    live()
    if (moving) {
      for (const bot of bots) {
        bot.setControlState('forward', i % 2 === 0)
        bot.setControlState('back', i % 2 === 1)
      }
    }
    await sleep(rows[0].t + (i + 1) * 500 - performance.now())
    if (!soak && i % 2) rows.push(sample())
  }
  for (const bot of bots) bot.clearControlStates()
  live()
  const last = rows.at(-1)
  const window = ticks.slice(start)
  assert(window.length && window.every(([, , online, active, playing, , , refs]) => online === 8 && active === count && refs === count && playing === (count ? 8 : 0)), name)
  if (soak) {
    report.phases.push({ name, start, end: ticks.length, markerUpdates, nights: [...raids.values()].filter(r => r.night).length })
    return
  }
  const times = window.map(row => row[1]).sort((a, b) => a - b)
  const allocated = window.at(-1)[8] - ticks[start - 1][8]
  assert(allocated > 0, 'Missing JVM allocation counters')
  if (heapPacing) report.rss[name] = rows.map(row => row.rss)
  const summary = { name, ticks: times.length, allocatedMiB: round(allocated / 2 ** 20),
    allocatedKiBPerTick: round(allocated / 1024 / window.length),
    nights: Array.from(raids.values()).filter(r => r.night).length, rssMiB: round(average(rows.map(s => s.rss))),
    cpuPct: round(100000 * (last.cpu - rows[0].cpu) / (last.t - rows[0].t)),
    p95: round(times[Math.ceil(0.95 * times.length) - 1]), max: round(times.at(-1)),
    online: 8, raids: count, markerUpdates, entities: window.at(-1)[5], chunks: window.at(-1)[6] }
  report.phases.push(summary)
  console.log(JSON.stringify(summary))
  if (memory) await memory.capture({ child, cwd, ticks, start, summary, sample })
}
async function join (i) {
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, username: tag + i, auth: 'offline', version: '1.21.11', viewDistance: 8, logErrors: false })
  bots.push(bot)
  if (guards) {
    const types = new Set(bot.registry.entitiesArray.filter(e => ['zombie', 'husk', 'drowned'].includes(e.name)).map(e => e.internalId))
    bot._client.on('spawn_entity', packet => {
      if (types.has(packet.type)) guards.packets.push([ticks.length, i, packet.entityId])
    })
  }
  bot.on('entitySpawn', entity => {
    if (['zombie', 'husk', 'drowned'].includes(entity.name)) {
      visibleGuards.add(entity.id)
      if (guards) guards.events.push([ticks.length, i, entity.id])
    }
  })
  bot._client.on('sync_entity_position', ({ entityId }) => {
    const name = bot.entities[entityId]?.name
    if (name === 'interaction' || name === 'item_display') markerUpdates++
  })
  for (const event of ['end', 'kicked', 'error']) bot.on(event, e => { failure ||= Error(`${bot.username} ${event} ${e}`) })
  const lines = []
  bot.on('messagestr', (text, type) => { if (type !== 'game_info') lines.push(text) })
  bot.command = async (command, expect) => {
    const cursor = lines.length
    if (command) bot.chat('/' + command)
    const response = () => lines.slice(cursor).find(line => line.includes(expect))
    await wait(response, `${bot.username} ${command} -> ${expect}`)
    return response()
  }
  await bot.command('', 'Craftov 迁移测试')
  assert.match(bot._client.uuid, /^[a-f0-9-]{36}$/i)
  bot.profile = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')))
  assert.equal(bot.profile().money, Math.max(1000000, rounds * 43000))
}
function funded (bot) {
  const { name, loadout, money } = bot.profile()
  assert.equal(name, bot.username)
  return money >= 43000 && [3, 4, 5, 6, 7].some(slot => loadout[slot]?.id === 'quantum_cpu')
}
async function restock (bot) {
  if (funded(bot)) return
  bot.chat('/cv stash')
  // Without a downloaded pack, the stash uses a vanilla model. Check the named
  // reserve in its seeded slot and still require the actual item in the saved loadout.
  await wait(() => {
    const cell = bot.currentWindow?.slots[9]?.componentMap
    return cell?.get('item_model')?.data === 'craftov:quantum_cpu' ||
      text(cell?.get('custom_name')?.data).includes('量子处理器')
  }, 'reserve in stash')
  const page = bot.currentWindow
  await bot.clickWindow(9, 0, 0)
  await wait(() => bot.currentWindow && bot.currentWindow !== page && funded(bot), 'saved pocket item')
  bot.closeWindow(bot.currentWindow)
}
const pools = ['rustport NORMAL', 'rustport CONFIDENTIAL', 'chiyuan SECRET', 'proving NORMAL']
// #287 is absent from the original benchmark baseline. Check admission only on integrated builds.
async function quote (bot, pool) {
  const [map, tier] = pool.split(' ')
  const [minimum, fee] = { NORMAL: [0, 0], CONFIDENTIAL: [60000, 32000], SECRET: [250000, 43000] }[tier]
  const balance = bot.profile().money
  const line = await bot.command('cv quote ' + tier, '战备值 ◈')
  const gear = Number(line.match(/战备值 ◈(\d+)/)?.[1])
  assert(gear >= minimum && gear >= pocketValue, line)
  assert(line.includes(`要求 ◈${minimum} · 入场费 ◈${fee} ·`) && line.includes(`余额 ◈${balance} · 自动投保已关闭`), line)
  return { map, tier, fee, remaining: balance - fee }
}

async function roundTrip (name, concurrent) {
  const from = ticks.length
  // UI and disk confirmation are outside both the queue and play timing windows.
  await Promise.all(bots.map(restock))
  assert(bots.every(funded))
  const destinations = bots.map((_, i) => pools[concurrent ? Math.floor(i / 2) : 0])
  const quotes = checkAdmission && await Promise.all(bots.map((bot, i) => quote(bot, destinations[i])))
  visibleGuards.clear()
  if (guards && name === 'same') guards.begin = ticks.length
  const n = concurrent ? 4 : 1
  const start = performance.now()
  const first = ticks.length
  await Promise.all(bots.map((bot, i) => bot.command(i % 2 ? '' : 'cv queue ' + destinations[i], '行动 #')))
  const clientMs = round(performance.now() - start)
  assert.equal(raids.size, n)
  const launches = Array.from(raids.values(), r => {
    assert.equal(r.arrivals.length, 8 / n)
    return round(Math.max(...r.arrivals))
  })
  const launchAllocatedMiB = round((ticks.at(-1)[8] - ticks[first - 1][8]) / 2 ** 20)
  const launchMaxTick = round(Math.max(...ticks.slice(first).map(r => r[1])))
  await sleep(1500)
  if (guards && name === 'same') guards.moving = ticks.length
  await phase(name, soak ? 16 : 10, n, true)
  if (guards && name === 'same') {
    Object.assign(guards, { end: ticks.length, visible: visibleGuards.size, jar: report.jar, inputs: report.inputs, seed })
    fs.writeFileSync(path.join(cwd, 'guards.json'), JSON.stringify(guards, null, 2) + '\n')
  }
  // Random spawns can be out of sight. Keep every round in a continuous run.
  if (!soak) assert(visibleGuards.size > 0, `${name} had no visible guards`)
  if (soak || heapTrial || label === 'after') assert.equal(markerUpdates, 0, `${name} streamed stationary markers`)
  if (quotes) {
    for (const [i, bot] of bots.entries()) {
      const { map, tier, fee, remaining } = quotes[i]
      const { activeRaid, deployment, money } = bot.profile()
      assert(activeRaid && activeRaid === deployment.raid)
      assert.deepEqual([deployment.map, deployment.tier, deployment.entryFee, deployment.premium, money],
        [map, tier, fee, 0, remaining], bot.username)
    }
  }
  const leave = performance.now()
  await Promise.all(bots.map(bot => bot.command('cv leave confirm', '已放弃')))
  await wait(() => raids.size === 0 && ticks.at(-1)[3] === 0, 'close all raids')
  const closeMs = round(performance.now() - leave)
  const checkpoint = emptyConfirmations
  child.stdin.write('list\n')
  await wait(() => emptyConfirmations > checkpoint, 'all seats released after ' + name)
  const closed = ticks.length
  if (heapPacing) {
    const expected = report.settlements.length + 1
    for (const [i, bot] of bots.entries()) {
      const saved = bot.profile()
      assert(!saved.activeRaid && !saved.deployment, bot.username)
      assert.deepEqual([saved.stats.raids, saved.stats.deaths, saved.reports.length], [expected, expected, expected])
      const fee = [0, 32000, 43000, 0][Math.floor(i / 2)]
      const rewards = saved.reports.reduce((sum, r) => sum + (r.levelReward || 0), 0)
      assert.equal(saved.money, 1000000 - fee * (expected - 1) + rewards, bot.username)
    }
    report.settlements.push(bots.length)
  }
  let rewards = 0
  if (quotes) {
    for (const [i, bot] of bots.entries()) {
      const saved = bot.profile()
      const reward = soak ? saved.reports[0].levelReward || 0 : 0
      assert(!saved.activeRaid && !saved.deployment && saved.money === quotes[i].remaining + reward, bot.username)
      if (soak) {
        assert.deepEqual([saved.stats.raids, saved.stats.deaths], [name, name], bot.username)
        rewards += reward
      }
    }
    console.log(`PASS ${name}: eight quotes, deployment fees and settled balances`)
  }
  const launch = { clientMs, launches, launchMaxTick, launchAllocatedMiB, closeMs, visibleGuards: visibleGuards.size }
  if (soak) {
    const warm = ticks[report.phases[0].end - 1]
    const restored = row => row[2] === 8 && row[3] === 0 && row[4] === 0 && row[5] === 0 &&
      row[6] === warm[6] && row[7] === 0 && row[11] === warm[11]
    await wait(() => ticks.length >= closed + 100 && ticks.slice(-100).every(restored), 'stable warm templates')
    Object.assign(launch, { from, queue: first, closed, released: ticks.length, rewards })
    console.log(`Restored ${warm[11]} bases, ${warm[6]} chunks at tick ${ticks.length}, RSS ${report.rss.at(-1)[1]} MiB`)
  }
  Object.assign(report.phases.at(-1), launch)
  console.log(JSON.stringify(launch))
}
async function repeatRaids () {
  // Associate each external RSS sample with the last complete tick seen by the driver.
  function record () {
    try {
      live()
      const { rss } = sample()
      assert(rss > 0)
      report.rss.push([ticks.length - 1, round(rss)])
    } catch (error) { failure ||= error }
  }
  record()
  const timer = setInterval(record, 1000)
  try {
    await phase('lobby', 6, 0)
    report.pools = pools
    for (let i = 1; i <= rounds; i++) {
      await roundTrip(i, true)
      fs.writeFileSync(path.join(cwd, 'checkpoint.json'), JSON.stringify(report))
    }
    record()
    live()
  } finally { clearInterval(timer) }
}
async function run () {
  await wait(() => ready && ticks.length, 'probe')
  if (schedulerTrial) assert.equal(report.scheduler, label === 'before' ? 'stock' : 'paced', 'scheduler path')
  assert.equal(exec('lsof', ...listen).replace(/\nf\d+/g, ''), `p${child.pid}\nn127.0.0.1:${port}`)
  if (memory) verify(child, cwd, port)
  await Promise.all(Array.from({ length: 8 }, (_, i) => join(i)))
  for (let i = 0; i < 8; i += 2) {
    await bots[i].command('party invite ' + bots[i + 1].username, '已发出邀请')
    await bots[i + 1].command('party accept', '已加入小队')
  }
  await sleep(2000)
  if (soak) await repeatRaids()
  else {
    await phase('lobby', 5, 0)
    await roundTrip('same', false)
    await roundTrip('parallel', true)
    await roundTrip('repeat', true)
    await phase('released', 15, 0)
  }
  // Include login, chunk streaming, lobby transitions and retirement. Stop before forced GC.
  if (heapPacing) report.heapTicks = ticks.length
  report.totalAllocatedMiB = round((ticks.at(-1)[8] - ticks[0][8]) / 2 ** 20)
  report.processCpuSec = round((ticks.at(-1)[9] - ticks[0][9]) / 1e9)
  report.elapsedSec = round((ticks.at(-1)[0] - ticks[0][0]) / 1000)
  if (pacing) {
    const intervals = ticks.slice(1).map((row, i) => (row[10] - ticks[i][10]) / 1e6).sort((a, b) => a - b)
    assert(intervals.length && intervals.every(ms => ms > 0))
    const quantile = q => round(intervals[Math.ceil(q * intervals.length) - 1])
    report.schedulerCpuSec = round((ticks.at(-1)[11] - ticks[0][11]) / 1e9)
    assert(report.schedulerCpuSec > 0 && report.schedulerCpuSec <= report.processCpuSec)
    Object.assign(report, { intervalP01: quantile(.01), intervalP50: quantile(.5), intervalP99: quantile(.99),
      intervalMax: round(intervals.at(-1)), intervalsOver55ms: intervals.filter(ms => ms > 55).length })
  }
  const warm = soak ? ticks[report.phases[0].end - 1][6] : report.phases[0].chunks
  assert(ticks.slice(-100).every(tick => tick[6] === warm), 'last 100 ticks must hold only the warm map set')
  if (memory) return memory.finish(report, ticks, cwd)
  child.stdin.write('list\n')
  verify(child, cwd, port)
  exec('jcmd', child.pid, 'GC.run')
  await sleep(1000)
  verify(child, cwd, port)
  const heap = exec('jcmd', child.pid, 'GC.heap_info').match(/heap.*?used (\d+)K/)
  assert(heap, 'Expected G1 heap usage')
  report.liveMiB = round(Number(heap[1]) / 1024)
  report.postGcRssMiB = round(sample().rss)
  console.log('Live MiB', report.liveMiB, 'RSS after GC', report.postGcRssMiB)
  fs.writeFileSync(path.join(cwd, 'report.json'), JSON.stringify(report, null, 2) + '\n')
}
run().catch(error => { console.error(error); process.exitCode = 1 }).finally(async () => {
  for (const bot of bots) bot.quit()
  child.stdin.write('stop\n')
  for (let i = 0; i < 120 && child.exitCode === null && !child.signalCode; i++) await sleep(100)
  if (child.exitCode !== 0) { child.kill('SIGKILL'); process.exitCode = 1 }
  // Rejected samples still need an explicit shutdown receipt before their files can be removed.
  if (memory && child.exitCode === 0 && !child.signalCode) {
    const listener = spawnSync('lsof', listen, { encoding: 'utf8' })
    assert(listener.status === 1 && !listener.error && !listener.stderr && !listener.stdout, 'unconfirmed port release')
    console.log(`MEMORY_TRIAL_STOPPED ${cwd} ${child.pid}`)
  } else if ((heapPacing || schedulerTrial) && !process.exitCode) {
    assert.equal(spawnSync('lsof', listen).status, 1, 'listener still open')
    if (schedulerTrial) console.log(`PASS scheduler=${report.scheduler} jar=${report.jar} clean shutdown and listener released`)
  }
})
