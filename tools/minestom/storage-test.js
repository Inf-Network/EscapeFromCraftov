// Run with node tools/minestom/storage-test.js after :platform:minestom:installDist.
// Every boot uses the same fresh directory. Only the server writes the test profile.
const assert = require('node:assert/strict')
const { spawn } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const os = require('node:os')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const host = '127.0.0.1'
const port = Number(process.env.PORT || 26146)
assert([26146, 26223].includes(port))
const username = 'store' + randomBytes(5).toString('hex')
let cwd, server, client, uuid, interrupted

async function wait (check, what, timeout = 15000) {
  const until = Date.now() + timeout
  while (true) {
    if (interrupted) throw interrupted
    const result = check()
    if (result) return result
    if (Date.now() >= until) throw Error(`Timeout waiting for ${what}`)
    await sleep(40)
  }
}

function running () {
  if (server.error) throw server.error
  if (server.closed || server.child.exitCode != null || server.child.signalCode != null) {
    throw Error(`Minestom exited unexpectedly (${server.child.signalCode ?? server.child.exitCode})`)
  }
}

async function start () {
  assert(!server || server.closed)
  // Inherit neither map/pack overrides nor JVM options pointing to another installation.
  const child = spawn(launcher, [], {
    cwd,
    env: {
      PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8',
      HOME: cwd, TMPDIR: cwd,
      CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port),
      CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '5'
    }
  })
  const current = { child, log: '', stdout: '', closed: false }
  server = current
  child.on('error', error => { current.error = error })
  child.stdin.on('error', error => { current.error = error })
  child.once('close', () => { current.closed = true })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => {
      current.log = (current.log + text).slice(-8000)
      if (stream === child.stdout) current.stdout += text
    })
  }
  // If the port is occupied, our own child must fail before any bot can connect.
  await wait(() => {
    running()
    return current.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`))
  }, `our Minestom on ${host}:${port}`, 45000)
}

async function stop (crash = false) {
  running()
  const { child } = server
  if (crash) assert(child.kill('SIGKILL'))
  else child.stdin.write('stop\n')
  await wait(() => server.closed, 'Minestom shutdown', 30000)
  if (crash) assert.equal(child.signalCode, 'SIGKILL')
  else assert.equal(child.exitCode, 0, 'clean stop')
  await wait(() => client.ended, 'connection closed by server')
}

function connected () {
  running()
  if (client.error) throw client.error
  if (client.ended) throw Error('Unexpected bot disconnect')
}

async function expect (pattern, command) {
  const { bot, lines } = client
  const from = command ? lines.length : 0
  if (command) bot.chat(command)
  return wait(() => {
    connected()
    return lines.slice(from).find(line => pattern.test(line))
  }, `${command || 'login'} ${pattern}`, 30000)
}

async function login () {
  running()
  const bot = mineflayer.createBot({ host, port, username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
  const session = { bot, lines: [], ended: false }
  client = session
  bot.on('error', error => { session.error = error })
  bot.on('kicked', reason => { session.error = Error(`Kicked: ${JSON.stringify(reason)}`) })
  bot.once('end', () => { session.ended = true })
  bot.on('messagestr', (line, type) => {
    if (type !== 'game_info') session.lines.push(line)
  })
  await expect(/独立测试档案/)
  uuid ??= bot._client.uuid
  assert.match(uuid, /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i)
  assert.equal(bot._client.uuid, uuid, 'same account on every login')
}

async function relog (inRaid) {
  connected()
  client.bot.quit()
  await wait(() => client.ended, 'bot logout')
  // Confirm that the server actually processed the disconnect before reconnecting.
  const offset = server.stdout.length
  const state = `在线 0 · 活动对局 ${inRaid ? 1 : 0} · 保留席位 ${inRaid ? 1 : 0}`
  await wait(() => {
    running()
    if (server.stdout.slice(offset).includes(state)) return true
    server.child.stdin.write('list\n')
  }, state, 3500)
  await login()
}

function profile () {
  const file = path.join(cwd, 'minestom-data', 'players', uuid + '.json')
  const saved = JSON.parse(fs.readFileSync(file, 'utf8'))
  assert.equal(saved.uuid, uuid)
  assert.equal(saved.name, username)
  return saved
}

let openingBalance, firstExitBonus = 0

function checkSettled (saved, mail, extracts = 0) {
  assert.equal(saved.activeRaid ?? null, null)
  assert.equal(saved.deployment ?? null, null)
  assert.equal(saved.luck.deployed ?? null, null)
  assert.equal(saved.stats.raids ?? 0, extracts)
  assert.equal(saved.stats.extracts ?? 0, extracts)
  assert.equal(saved.money, openingBalance + extracts * firstExitBonus, 'unclaimed compensation must stay in mail')
  assert.deepEqual(saved.mail, mail, 'mail changed or was delivered twice')
}

async function checkLive (raids, extracts, letters) {
  const line = await expect(/测试档案 · 行动/, '/cv profile')
  assert.equal(line, `测试档案 · 行动 ${raids} 次 · 撤离 ${extracts} 次 · 邮件 ${letters} 封`)
}

async function checkLobby (mail, extracts = 0) {
  await expect(/^大厅$/, '/cv status')
  await checkLive(extracts, extracts, mail.length)
  checkSettled(profile(), mail, extracts)
}

async function deploy (mail) {
  await expect(/已加入匹配/, '/cv queue proving NORMAL')
  const location = await expect(/行动 #\d+ · proving · 小队 \d+/)
  // The deployment must already be durable when the server announces arrival.
  const saved = profile()
  assert(saved.activeRaid && saved.activeRaid === saved.deployment?.raid)
  assert.equal(saved.luck.deployed.raid, saved.activeRaid)
  assert.equal(saved.deployment.map, 'proving')
  assert.equal(saved.deployment.tier, 'NORMAL')
  assert.equal(saved.stats.raids, 1)
  assert.deepEqual(saved.mail, mail)
  await checkLive(1, 0, mail.length)
  return { location, saved }
}

async function interruptedRaid (mail, crash) {
  const { location, saved } = await deploy(mail)
  await relog(true)
  assert.equal(await expect(/行动 #\d+/), location, 'rejoin original raid and squad')
  await checkLive(1, 0, mail.length)
  assert.deepEqual(profile(), saved, 'reconnect must keep the original deployment')
  console.log('PASS live reconnect', saved.activeRaid)

  await stop(crash)
  // A clean shutdown must finish recovery itself. SIGKILL must leave it to first login.
  const stopped = profile()
  if (crash) assert.deepEqual(stopped, saved, 'crash lost the durable deployment')
  await start()
  await login()
  const recovered = profile()
  const letter = recovered.mail.at(-1)
  assert(letter?.id && !mail.some(old => old.id === letter.id), 'missing or reused letter ID')
  assert.equal(letter.title, '服务器维护补偿')
  assert.equal(letter.money, 5000)
  assert.equal(letter.claimed, false)
  mail.push(letter)
  if (!crash) checkSettled(stopped, mail)
  assert.deepEqual(recovered.loadout, saved.deployment.loadout)
  assert.deepEqual(recovered.secure, saved.deployment.secure)
  await checkLobby(mail)
  await relog(false)
  await checkLobby(mail)
  console.log('PASS', crash ? 'SIGKILL' : 'stop', 'recovery and second login, letters:', mail.length)
}

async function run () {
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'craftov-storage-'))
  console.log('Isolated Minestom', cwd, username)
  const mail = []
  await start()
  await login()
  openingBalance = profile().money
  assert.equal(openingBalance, 150000, 'fresh account gets the standard starter balance')
  await checkLive(0, 0, 0)
  await interruptedRaid(mail, false)
  await interruptedRaid(mail, true)

  await deploy(mail)
  // The only contract a new account can complete just by walking home is one extraction.
  firstExitBonus = profile().tasks.find(t => t.kind === 'EXTRACT' && t.target === 1)?.reward ?? 0
  const { bot } = client
  const { x, z } = bot.entity.position
  await bot.look(Math.atan2(x - 8.5, z - 8.5), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => {
      connected()
      return Math.hypot(bot.entity.position.x - 8.5, bot.entity.position.z - 8.5) < 1.2
    }, 'walking into extraction')
  } finally {
    bot.clearControlStates()
  }
  await expect(/撤离成功/)
  await checkLobby(mail, 1)
  await stop()
  checkSettled(profile(), mail, 1)
  await start()
  await login()
  await checkLobby(mail, 1)
  await stop()
  checkSettled(profile(), mail, 1)
  console.log('PASS physical extraction persists across restart without compensation')
}

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => { interrupted = Error(signal) })
}

run().catch(error => {
  process.exitCode = 1
  console.error(error, client?.lines, server?.log)
}).finally(async () => {
  if (client && !client.ended) client.bot.quit()
  if (server && !server.closed) {
    const { child } = server
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
