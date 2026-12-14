// Run from a linked worktree with an isolated Paper distribution in build/papi-input.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { randomBytes, createHash } = require('node:crypto')
const { createRequire } = require('node:module')
const { spawn, execFileSync } = require('node:child_process')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const input = path.join(root, 'build/papi-input')
const port = 26260
let interrupted = false
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = true })
const servers = []
let bot, directory
async function wait (check, step, ms = 18000) {
  const until = Date.now() + ms
  while (!check()) {
    for (const proc of servers) {
      if (!proc.stopping && proc.closed) throw Error(`JVM exited at ${step}, see ${proc.log}`)
    }
    if (interrupted || Date.now() >= until) throw Error(`Timeout at ${step}`)
    await sleep(65)
  }
}
function verifyListener (server, port) {
  const lines = execFileSync('lsof', ['-nP', '-a', '-p', String(server.child.pid), `-iTCP:${port}`, '-sTCP:LISTEN', '-Fn'], { encoding: 'utf8' })
  assert.deepEqual(lines.split('\n').filter(s => s.startsWith('n')), [`n127.0.0.1:${port}`])
}
function launch (cwd, args, dir) {
  const log = path.join(cwd, 'console.log')
  const fd = fs.openSync(log, 'w')
  const child = spawn('java', ['-Djava.awt.headless=true', '-Xmx1G', '-XX:ActiveProcessorCount=4', ...args], {
    cwd, stdio: ['pipe', fd, fd], env: { PATH: process.env.PATH, HOME: cwd, LANG: 'en_US.UTF-8',
      CRAFTOV_PUBLIC_DIR: dir, CRAFTOV_PORT: String(port), CRAFTOV_AUTH: 'local', CRAFTOV_WAIT_SECONDS: '7' }
  })
  fs.closeSync(fd)
  const server = { child, log, read: () => fs.readFileSync(log, 'utf8') }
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
async function check (server, expected) {
  const labels = ['available', 'online', 'lobby', 'queued', 'playing', 'practice', 'raids']
  const pattern = labels.map(label => `%craftov_${label}%`).join('/')
  const token = randomBytes(4).toString('hex')
  let next = 0
  await wait(() => {
    if (Date.now() > next) {
      server.child.stdin.write(`papi parse --null ${token}:${pattern}\n`)
      next = Date.now() + 450
    }
    return server.read().includes(`${token}:${expected}`)
  }, 'PlaceholderAPI ' + expected, 11000)
  console.log('PASS PlaceholderAPI', expected)
}
async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  assert(fs.readFileSync(path.join(input, 'eula.txt'), 'utf8').split(/\r?\n/).includes('eula=true'), 'Use the accepted test instance EULA')
  const plugin = 'PlaceholderAPI-2.12.3.jar'
  assert.equal(createHash('sha256').update(fs.readFileSync(path.join(input, plugin))).digest('hex'), 'fde03259f5af6938f3c33eeb4d814000a1adabf1d2304ce14970be81f609a437')
  const dir = fs.mkdtempSync(path.join(root, 'build/papi-run-'))
  directory = dir
  console.log(dir)
  const paper = path.join(dir, 'paper')
  const game = path.join(dir, 'game')
  fs.mkdirSync(path.join(paper, 'plugins'), { recursive: true })
  fs.mkdirSync(game)
  for (const name of ['paper.jar', 'cache', 'versions', 'libraries', 'eula.txt']) {
    fs.cpSync(path.join(input, name), path.join(paper, name), { recursive: true })
  }
  fs.copyFileSync(path.join(input, plugin), path.join(paper, 'plugins', plugin))
  fs.copyFileSync(path.join(root, 'platform/paper-bridge/build/libs/craftov-paper-bridge.jar'), path.join(paper, 'plugins/bridge.jar'))
  fs.writeFileSync(path.join(paper, 'server.properties'), `server-ip=127.0.0.1
server-port=26261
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
    const proxy = launch(paper, ['-jar', 'paper.jar', 'nogui'], dir)
    await wait(() => /Done \(.*\)!/.test(proxy.read()), 'Paper', 100000)
    verifyListener(proxy, 26261)
    return proxy
  }
  let lobby = await startPaper()
  const offline = 'false/0/0/0/0/0/0'
  await check(lobby, offline)
  const minestom = launch(game, ['-cp', path.join(root, 'platform/minestom/build/install/craftov/lib/*'),
    'net.infnetwork.snowball.craftov.minestom.Server'], dir)
  await wait(() => minestom.read().includes(`127.0.0.1:${port} maps=`), 'own game')
  await check(lobby, 'true/0/0/0/0/0/0')
  lobby.child.stdin.write('papi reload\n')
  await sleep(1100)
  await check(lobby, 'true/0/0/0/0/0/0')
  const username = 'pp' + randomBytes(4).toString('hex')
  verifyListener(minestom, port)
  bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline' })
  const lines = []
  bot.on('messagestr', line => lines.push(line))
  await wait(() => lines.some(line => line.includes('独立测试档案')), 'online')
  await check(lobby, 'true/1/1/0/0/0/0')
  bot.chat('/cv queue proving NORMAL')
  await check(lobby, 'true/1/0/1/0/0/0')
  await check(lobby, 'true/1/0/0/1/0/1')
  assert(!fs.readFileSync(path.join(dir, 'craftov-counts.txt'), 'utf8').includes(username))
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
