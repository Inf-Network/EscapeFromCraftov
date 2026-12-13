// Run once per already-started server in a linked worktree. See docs/benchmarks/.
const { execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const { once } = require('node:events')
const fs = require('node:fs')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const { createRequire } = require('node:module')

const root = path.resolve(__dirname, '../..')
const target = process.argv[2]
const port = target === 'paper' ? 26141 : target === 'minestom' ? 26142 : null
if (!port || process.argv.length !== 3) throw new Error('Usage: node tools/minestom/bench.js paper|minestom')
if (!fs.statSync(path.join(root, '.git')).isFile()) throw new Error('Use a linked worktree')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const host = '127.0.0.1'
const version = '1.21.11'
const count = 8
const tag = 'Idle' + randomBytes(4).toString('hex')
const bots = new Set()
const controller = new AbortController()
const { signal } = controller
const wait = ms => sleep(ms, undefined, { signal })
const round = x => Math.round(x * 100) / 100
const run = (cmd, ...args) => execFileSync(cmd, args, { encoding: 'utf8', timeout: 5000 }).trim()

// Match the listening JVM, not Gradle, a wrapper, the client, or another checkout.
function listener (tcpPort) {
  const lines = run('lsof', '-nP', '-a', `-iTCP:${tcpPort}`, '-sTCP:LISTEN', '-Fpcn').split('\n')
  const pids = lines.filter(line => line.startsWith('p'))
  if (pids.length !== 1 || !lines.includes('cjava') || !lines.includes(`n${host}:${tcpPort}`)) {
    throw new Error(`Expected one loopback Java listener on ${tcpPort}`)
  }
  return pids[0].slice(1)
}

function checkConnections (pid, expected) {
  const sockets = run('lsof', '-nP', '-a', '-p', pid, `-iTCP:${port}`, '-Fn').split('\n')
  const connected = sockets.filter(line => line.startsWith(`n${host}:${port}->`)).length
  if (!sockets.includes(`n${host}:${port}`) || connected !== expected) {
    throw new Error(`Expected ${expected} connections on ${port}, found ${connected}`)
  }
}

// ps TIME is cumulative user + system CPU. A window delta avoids the decaying %CPU average.
function sample (pid, start) {
  const [rss, time] = run('ps', '-p', pid, '-o', 'rss=,time=').split(/\s+/)
  const cpu = time.split(':').reduce((seconds, field) => seconds * 60 + Number(field), 0)
  if (!(Number(rss) > 0 && Number.isFinite(cpu))) throw new Error(`Bad ps reading: ${rss} ${time}`)
  return [round(performance.now() - start), Number(rss), round(cpu)]
}

async function measure (pid, clients, seconds) {
  checkConnections(pid, clients)
  console.error(`${target}: ${clients} clients, sampling ${seconds}s`)
  const start = performance.now()
  const points = [sample(pid, start)]
  for (let i = 1; i <= seconds; i++) {
    await wait(start + i * 1000 - performance.now())
    points.push(sample(pid, start))
  }
  checkConnections(pid, clients)
  signal.throwIfAborted()
  const rss = points.map(row => row[1] / 1024)
  const last = points.at(-1)
  const cpuPct = 100000 * (last[2] - points[0][2]) / (last[0] - points[0][0])
  return {
    clients, cpuPct: round(cpuPct), rssMeanMiB: round(rss.reduce((a, b) => a + b) / rss.length),
    rssMinMiB: round(Math.min(...rss)), rssMaxMiB: round(Math.max(...rss)), points
  }
}

async function join (index) {
  const username = tag + index
  const timing = { username, packs: 0 }
  const start = performance.now()
  const bot = mineflayer.createBot({
    host, port, username, version, auth: 'offline', viewDistance: 8, logErrors: false,
    plugins: { resource_pack: false }
  })
  bots.add(bot)
  const fail = reason => {
    if (bots.has(bot)) controller.abort(new Error(`${username}: ${reason}`))
  }
  bot.on('error', fail)
  bot.on('end', fail)
  bot.on('kicked', reason => fail(JSON.stringify(reason)))
  bot._client.on('add_resource_pack', ({ uuid }) => {
    timing.packs++
    for (const result of [3, 4, 0]) bot._client.write('resource_pack_receive', { uuid, result })
  })
  bot.once('login', () => {
    timing.loginMs = round(performance.now() - start)
    timing.serverViewDistance = bot.game.serverViewDistance
  })
  const timer = setTimeout(() => fail('spawn timed out'), 20000)
  try {
    await once(bot, 'spawn', { signal })
    timing.spawnMs = round(performance.now() - start)
    if (timing.loginMs == null) throw new Error('spawn without login')
    console.error(`${username} login ${timing.loginMs}ms, spawn ${timing.spawnMs}ms`)
    return timing
  } finally {
    clearTimeout(timer)
  }
}

function disconnect () {
  for (const bot of bots) {
    bots.delete(bot)
    bot.quit()
  }
}

async function main () {
  const pid = listener(port)
  const cwd = run('lsof', '-a', '-p', pid, '-d', 'cwd', '-Fn').split('\n').find(line => line.startsWith('n')).slice(1)
  if ((cwd !== root && !cwd.startsWith(root + '/')) || (target === 'paper' && cwd !== path.join(root, 'server/run'))) {
    throw new Error('Server outside the expected worktree directory')
  }
  checkConnections(pid, 0)
  const result = {
    target, host, port, pid: Number(pid), started: new Date().toISOString(),
    processAge: run('ps', '-p', pid, '-o', 'etime='),
    jvmFlags: run('ps', '-ww', '-p', pid, '-o', 'command=').split(/\s+/).filter(arg => /^-X(ms|mx|X:\+Use\w+GC)/.test(arg)),
    node: process.version, mineflayer: fromBot('mineflayer/package.json').version, version,
    columns: ['elapsedMs', 'rssKiB', 'cpuSeconds'], logins: []
  }
  const whitelist = target === 'paper' && /^white-list=true$/m.test(fs.readFileSync(path.join(cwd, 'server.properties'), 'utf8'))
  const added = []
  const rcon = cmd => fromBot('./rcon')(cmd, { host, port: 26151 })
  try {
    if (whitelist) {
      if (listener(26151) !== pid) throw new Error('RCON does not belong to this JVM')
      for (let i = 0; i <= count; i++) {
        await rcon(`whitelist add ${tag}${i}`)
        added.push(tag + i)
      }
    }
    result.warmup = await join(0)
    await wait(3000)
    disconnect()
    await wait(5000)
    result.empty = await measure(pid, 0, 15)
    for (let i = 1; i <= count; i++) {
      if (i > 1) await wait(1000)
      result.logins.push(await join(i))
    }
    await wait(10000)
    result.idle = await measure(pid, count, 30)
  } finally {
    disconnect()
    await sleep(1000)
    for (const name of added) await rcon(`whitelist remove ${name}`)
  }
  checkConnections(pid, 0)
  signal.throwIfAborted()
  console.log(JSON.stringify(result, null, 2))
}

for (const sig of ['SIGTERM', 'SIGINT']) process.on(sig, () => controller.abort(new Error(sig)))
main().catch(err => {
  console.error(signal.reason || err)
  process.exitCode = 1
})
