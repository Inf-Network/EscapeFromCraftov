// Run from a linked worktree with an isolated Paper distribution in build/papi-input.
// --pools additionally needs the exported maps in build/world-content.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { randomBytes, createHash } = require('node:crypto')
const { createRequire } = require('node:module')
const { spawn, spawnSync } = require('node:child_process')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const input = path.join(root, 'build/papi-input')
const content = path.join(root, 'build/world-content')
const pools = process.argv.includes('--pools')
const port = 26260
const paperPort = 26261
let interrupted
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
const servers = []
let bot, directory
async function wait (check, step, ms = 18000) {
  const until = Date.now() + ms
  while (!check()) {
    for (const proc of servers) {
      if (!proc.stopping && proc.closed) throw Error(`JVM exited at ${step}, see ${proc.log}`)
    }
    if (interrupted) throw interrupted
    if (Date.now() >= until) throw Error(`Timeout at ${step}`)
    await sleep(65)
  }
}
function listeners (port) {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}
function verifyListener (server, port) {
  assert.deepEqual(listeners(port), [`p${server.child.pid}`, `n127.0.0.1:${port}`], `unexpected listener on ${port}`)
}
function launch (cwd, args, dir, settings = {}) {
  const log = path.join(cwd, 'console.log')
  const fd = fs.openSync(log, 'w')
  const child = spawn('java', ['-Djava.awt.headless=true', '-Xmx1G', '-XX:ActiveProcessorCount=4', ...args], {
    cwd, stdio: ['pipe', fd, fd], env: { PATH: process.env.PATH, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
      CRAFTOV_PUBLIC_DIR: dir, ...settings }
  })
  fs.closeSync(fd)
  const server = { child, dir, log, read: () => fs.readFileSync(log, 'utf8') }
  servers.push(server)
  child.once('close', () => { server.closed = true })
  child.on('error', () => { server.closed = true })
  child.stdin.on('error', () => {})
  return server
}
async function stop (server) {
  if (!server || server.closed) return
  server.stopping = true
  server.child.stdin.write('stop\n')
  for (let i = 0; i < 250 && !server.closed; i++) await sleep(100)
  if (!server.closed) {
    server.child.kill('SIGKILL')
    throw Error(`Failed shutdown ${server.log}`)
  }
  assert.equal(server.child.exitCode, 0)
}
function snapshot (dir) {
  const [header, ...rows] = fs.readFileSync(path.join(dir, 'craftov-queues.txt'), 'utf8').trimEnd().split('\n')
  assert.match(header, /^v1 \d+$/)
  // Check the full allowlist, including zero rows. No test map, private map or player data belongs here.
  assert.deepEqual(rows.map(row => row.split(' ')[0]).sort(), ['rustport_confidential', 'rustport_normal', 'rustport_secret'])
  for (const row of rows) assert.match(row, /^rustport_[a-z]+ [01]$/)
  const counts = fs.readFileSync(path.join(dir, 'craftov-counts.txt'), 'utf8').trimEnd().split(' ')
  assert.match(counts.join(' '), /^v1 \d+(?: \d+){5}$/)
  // The two atomic renames can straddle this read. Wait for a matching pair.
  if (header !== counts.slice(0, 2).join(' ')) return null
  return { updated: Number(counts[1]), totals: counts.slice(2).join('/'), rows: rows.sort() }
}
async function check (server, expected, normal = 0, confidential = 0) {
  const labels = ['available', 'online', 'lobby', 'queued', 'playing', 'practice', 'raids']
  const totals = expected.split('/').slice(2).join('/')
  if (pools) {
    labels.push('queued_rustport_normal', 'QuEuEd_RuStPoRt_NoRmAl', 'queued_rustport_confidential',
      'queued_rustport_secret', 'queued_proving_normal', 'queued_chiyuan_confidential', 'queued_unknown_normal')
    expected += `/${normal}/${normal}/${confidential}/0/0/0/0`
  }
  const pattern = labels.map(label => `%craftov_${label}%`).join('/')
  const token = randomBytes(4).toString('hex')
  const answers = new RegExp(`${token}:((?:true|false)(?:/\\d+){${labels.length - 1}}):end`, 'g')
  let next = 0
  await wait(() => {
    if (Date.now() > next) {
      server.child.stdin.write(`papi parse --null ${token}:${pattern}:end\n`)
      next = Date.now() + 450
    }
    const output = server.read()
    if (pools) {
      // Polling may cross a publication boundary, but private pools must never be visible.
      for (const match of output.matchAll(answers)) {
        assert.deepEqual(match[1].split('/').slice(-3), ['0', '0', '0'], 'non-public pool leaked through PAPI')
      }
      if (expected.startsWith('true/')) {
        if (!fs.existsSync(path.join(server.dir, 'craftov-queues.txt'))) return false
        const current = snapshot(server.dir)
        if (!current || current.totals !== totals) return false
        assert.deepEqual(current.rows, [`rustport_confidential ${confidential}`, `rustport_normal ${normal}`, 'rustport_secret 0'])
      }
    }
    return output.includes(`${token}:${expected}:end`)
  }, 'PlaceholderAPI ' + expected, 11000)
  console.log('PASS PlaceholderAPI', expected)
}

async function exercisePools (lobby, minestom, lines, offline) {
  const home = 'true/1/1/0/0/0/0'
  const queued = 'true/1/0/1/0/0/0'
  async function command (text, reply) {
    const start = lines.length
    bot.chat('/cv ' + text)
    await wait(() => lines.slice(start).some(line => line.includes(reply)), text)
  }
  async function join (map, tier) {
    await command(`queue ${map} ${tier}`, `已加入匹配 ${map} · ${tier}`)
    await check(lobby, queued, Number(map === 'rustport' && tier === 'NORMAL'),
      Number(map === 'rustport' && tier === 'CONFIDENTIAL'))
  }
  // The global count must reach one even when the pool is deliberately hidden.
  for (const [map, tier] of [['proving', 'NORMAL'], ['chiyuan', 'CONFIDENTIAL'],
    ['rustport', 'CONFIDENTIAL'], ['rustport', 'NORMAL']]) {
    await join(map, tier)
    await command('cancel', '已取消匹配')
    await check(lobby, home)
  }
  await join('rustport', 'NORMAL')
  lobby.child.stdin.write('papi reload\n')
  await sleep(1100)
  await check(lobby, queued, 1)
  await wait(() => lines.some(line => /行动 #\d+ · rustport · 小队/.test(line)), 'landed in rustport', 45000)
  await check(lobby, 'true/1/0/0/1/0/1')
  await command('leave confirm', '已放弃本次行动')
  await check(lobby, home)

  // Leave an actual nonzero last sample on disk so a cached zero cannot pass the expiry check.
  await join('rustport', 'NORMAL')
  await stop(minestom)
  const last = snapshot(lobby.dir)
  assert(last && last.rows.includes('rustport_normal 1'), 'missing nonzero final queue sample')
  await check(lobby, offline)
  assert(Date.now() - last.updated >= 5000, 'queue was not stale yet')
  console.log('PASS public queue opt-in, cancellation, reload, deployment, private pools and expired nonzero counts')
}
async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  for (const number of [port, paperPort]) assert.deepEqual(listeners(number), [], `port ${number} busy`)
  const maps = ['chiyuan', 'proving', 'rustport']
  if (pools) for (const map of maps) fs.accessSync(path.join(content, 'maps', map + '.yml'), fs.constants.R_OK)
  assert(fs.readFileSync(path.join(input, 'eula.txt'), 'utf8').split(/\r?\n/).includes('eula=true'), 'Use the accepted test instance EULA')
  const plugin = 'PlaceholderAPI-2.12.3.jar'
  assert.equal(createHash('sha256').update(fs.readFileSync(path.join(input, plugin))).digest('hex'), 'fde03259f5af6938f3c33eeb4d814000a1adabf1d2304ce14970be81f609a437')
  const dir = fs.mkdtempSync(path.join(root, 'build/papi-run-'))
  directory = dir
  console.log(dir)
  const paper = path.join(dir, 'paper')
  const game = path.join(dir, 'game')
  const shared = path.join(dir, 'public')
  fs.mkdirSync(shared)
  fs.mkdirSync(path.join(paper, 'plugins'), { recursive: true })
  fs.mkdirSync(game)
  const username = 'pp' + randomBytes(4).toString('hex')
  if (pools) {
    // The unlisted map only has higher tiers. Seed a qualifying local account before login.
    const uuid = fromBot('minecraft-protocol/src/datatypes/uuid').nameToMcOfflineUUID(username)
    const players = path.join(game, 'minestom-data/players')
    fs.mkdirSync(players, { recursive: true })
    fs.writeFileSync(path.join(players, uuid + '.json'), JSON.stringify({ name: username, uuid,
      receivedStarter: true, briefed: true, tutorialDone: true, level: 9, money: 500000,
      loadout: { 3: { id: 'quantum_cpu', amount: 1 } } }), { flag: 'wx' })
  }
  for (const name of ['paper.jar', 'cache', 'versions', 'libraries', 'eula.txt']) {
    fs.cpSync(path.join(input, name), path.join(paper, name), { recursive: true })
  }
  fs.copyFileSync(path.join(input, plugin), path.join(paper, 'plugins', plugin))
  fs.copyFileSync(path.join(root, 'platform/paper-bridge/build/libs/craftov-paper-bridge.jar'), path.join(paper, 'plugins/bridge.jar'))
  fs.writeFileSync(path.join(paper, 'server.properties'), `server-ip=127.0.0.1
server-port=${paperPort}
online-mode=false
white-list=true
view-distance=2
simulation-distance=2
enable-rcon=false
enable-query=false
generate-structures=false
level-type=minecraft:flat
`)
  const startPaper = async () => {
    assert.deepEqual(listeners(paperPort), [], `port ${paperPort} busy`)
    const proxy = launch(paper, ['-jar', 'paper.jar', 'nogui'], shared)
    await wait(() => /Done \(.*\)!/.test(proxy.read()), 'Paper', 100000)
    verifyListener(proxy, paperPort)
    return proxy
  }
  let lobby = await startPaper()
  const offline = 'false/0/0/0/0/0/0'
  await check(lobby, offline)
  assert.deepEqual(listeners(port), [], `port ${port} busy`)
  const minestom = launch(game, ['-cp', path.join(root, 'platform/minestom/build/install/craftov/lib/*'),
    'net.infnetwork.snowball.craftov.minestom.Server'], shared, {
    CRAFTOV_PORT: String(port), CRAFTOV_AUTH: 'local', CRAFTOV_WAIT_SECONDS: pools ? '15' : '7',
    ...(pools ? { CRAFTOV_CONTENT: content, CRAFTOV_PUBLIC_QUEUES: 'rustport,proving' } : {})
  })
  const ready = new RegExp(`127\\.0\\.0\\.1:${port} maps=\\[([^\\]]+)\\]`)
  await wait(() => ready.test(minestom.read()), 'own game', 45000)
  if (pools) assert.deepEqual(ready.exec(minestom.read())[1].split(', ').sort(), maps, 'expected the three exported maps')
  await check(lobby, 'true/0/0/0/0/0/0')
  lobby.child.stdin.write('papi reload\n')
  await sleep(1100)
  await check(lobby, 'true/0/0/0/0/0/0')
  verifyListener(minestom, port)
  bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  const lines = []
  bot.on('messagestr', line => lines.push(line))
  bot.on('error', error => {
    if (minestom.stopping && error.code === 'ECONNRESET') console.log('Expected bot disconnect after server stop')
    else interrupted = error
  })
  bot.on('kicked', reason => { if (!minestom.stopping) interrupted = Error(JSON.stringify(reason)) })
  await wait(() => lines.some(line => line.includes('独立测试档案')), 'online')
  await check(lobby, 'true/1/1/0/0/0/0')
  if (pools) return exercisePools(lobby, minestom, lines, offline)
  bot.chat('/cv queue proving NORMAL')
  await check(lobby, 'true/1/0/1/0/0/0')
  await check(lobby, 'true/1/0/0/1/0/1')
  assert(!fs.readFileSync(path.join(shared, 'craftov-counts.txt'), 'utf8').includes(username))
  assert(!fs.existsSync(path.join(shared, 'craftov-queues.txt')), 'unexpected queue file without opt-in')
  await stop(lobby)
  bot.chat('/cv leave confirm')
  await wait(() => lines.some(line => line.includes('行动结算')), 'game with Paper stopped')
  console.log('PASS settlement while Paper stopped')
  lobby = await startPaper()
  await check(lobby, 'true/1/1/0/0/0/0')
  bot.quit()
  await check(lobby, 'true/0/0/0/0/0/0')
  await stop(minestom)
  await check(lobby, offline)
  console.log('PASS stale counts after backend shutdown')
}
run().catch(error => {
  process.exitCode = 1
  console.error(error)
}).finally(async () => {
  if (bot) bot.quit()
  for (const server of servers.reverse()) await stop(server).catch(error => { process.exitCode = 1; console.error(error) })
  if (directory && !process.exitCode) fs.rmSync(directory, { recursive: true, force: true })
})
