// Run after installDist with this worktree's exported maps and tools/bot dependencies.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const host = '127.0.0.1', port = 27920
const prefix = 'Phase' + randomBytes(4).toString('hex')
const players = new Set()
let cwd, server, failure, closed = false, log = ''

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

async function wait (check, what, timeout = 15000) {
  const deadline = Date.now() + timeout
  while (!check()) {
    if (failure) throw failure
    if (closed || Date.now() >= deadline) throw Error('Failed waiting for ' + what)
    await sleep(25)
  }
}

async function start () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  assert.deepEqual(listener(), [], `Port ${port} is busy`)
  const content = path.join(root, 'build/world-content')
  fs.accessSync(path.join(content, 'maps/training.yml'))
  cwd = fs.mkdtempSync(path.join(root, 'build/practice-phase-'))
  server = spawn(path.join(root, 'platform/minestom/build/install/craftov/bin/craftov'), [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
    JAVA_OPTS: '-Djava.awt.headless=true -Dminestom.chunk-view-distance=6', CRAFTOV_CONTENT: content,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '30'
  } })
  server.once('error', e => { failure = e })
  server.once('close', () => { closed = true })
  server.stdin.on('error', e => { failure = e })
  for (const stream of [server.stdout, server.stderr]) stream.setEncoding('utf8').on('data', s => { log += s })
  await wait(() => log.includes(`${host}:${port} maps=[chiyuan, proving, rustport]`), 'own server', 45000)
}

async function login (suffix, handshake = true) {
  assert.deepEqual(listener(), [`p${server.pid}`, `n${host}:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ host, port, username, version: '1.21.11', auth: 'offline', viewDistance: 6, logErrors: false })
  players.add(bot)
  const lines = [], packets = []
  bot.send = (channel, ...bytes) => bot._client.write('custom_payload', { channel: 'craftov:' + channel, data: Buffer.from(bytes) })
  bot._client.on('custom_payload', ({ channel, data }) => {
    if (!/^craftov:(hello|state|practice|hud|hud_offer)$/.test(channel)) return
    const name = channel.slice(8)
    packets.push(`${name}=${data.toString('hex')}`)
    if (handshake && name === 'hello') bot.send('hello', 1)
    if (name === 'hud_offer') bot.send('hud_ack', 1)
  })
  bot.on('messagestr', (text, type) => { if (type !== 'game_info') lines.push(text) })
  bot.once('error', e => { failure = e })
  bot.once('kicked', () => { failure = Error(`Unexpected kick: ${username}`) })
  bot.once('end', () => { players.delete(bot) })
  bot.ask = async (cmd, expected) => {
    const mark = lines.length
    bot.chat('/cv ' + cmd)
    await wait(() => lines.slice(mark).some(s => s.includes(expected)), `${username} ${cmd} -> ${expected}`)
  }
  // A status reply is an ordering barrier, even when the expected result is silence.
  bot.check = async (status, expected) => {
    await bot.ask('status', status)
    assert.deepEqual(packets, expected, username)
  }
  await wait(() => lines.some(s => s.includes('独立测试档案')) && packets.includes('hello=01'), 'login')
  if (handshake) await wait(() => packets.includes('hud_offer=01'), 'hello reply')
  return bot
}

async function instances (count) {
  const from = log.length
  let next = 0
  await wait(() => {
    if (Date.now() > next) { server.stdin.write('list\n'); next = Date.now() + 250 }
    return log.slice(from).includes(`活动对局 0 · 保留席位 0 · 练习实例 ${count}`)
  }, 'private instances ' + count)
}

async function run () {
  await start()
  const lobby = ['hello=01', 'state=00', 'hud_offer=01']
  const a = await login('A')
  const b = await login('B', false)
  await a.check('大厅', lobby)
  a.send('practice', 2)
  await a.check('大厅', lobby)
  await a.ask('range', '已进入个人靶场')
  await b.ask('training', '已进入训练行动')
  await instances(2)
  await a.check('个人靶场', [...lobby, 'practice=01'])
  await b.check('训练行动', ['hello=01'])
  b.send('hello', 1, 2)
  await b.check('训练行动', ['hello=01'])
  b.send('hello', 1)
  b.send('hello', 1)
  const late = ['hello=01', 'state=00', 'practice=02', 'hud_offer=01']
  await b.check('训练行动', late)
  await a.ask('queue proving NORMAL', '练习期间不可用')
  await a.check('个人靶场', [...lobby, 'practice=01'])
  console.log('PASS isolated range and training, no extension before hello, delayed handshake and no raid HUD')

  await a.ask('leave', '原配装已恢复')
  const returned = [...lobby, 'practice=01', 'practice=00']
  await a.check('大厅', returned)
  await b.check('训练行动', late)
  await b.ask('leave', '原配装已恢复')
  await b.ask('training', '训练场正在重置')
  await b.check('大厅', [...late, 'practice=00'])
  await instances(0)
  await a.ask('queue proving NORMAL', '已加入匹配')
  await a.ask('cancel', '已取消匹配')
  await a.check('大厅', [...returned, 'state=01', 'state=00'])
  console.log('PASS both return paths, one clear per exit, rejected retry, unchanged v1 queue and lobby states')

  await a.ask('training', '已进入训练行动')
  await a.check('训练行动', [...returned, 'state=01', 'state=00', 'practice=02'])
  a.quit()
  await wait(() => !players.has(a), 'disconnect')
  await instances(0)
  const again = await login('A')
  await again.check('大厅', lobby)
  const vanilla = await login('C', false)
  await vanilla.ask('range', '已进入个人靶场')
  await vanilla.check('个人靶场', ['hello=01'])
  await vanilla.ask('leave', '原配装已恢复')
  await vanilla.check('大厅', ['hello=01'])
  await instances(0)
  await again.check('大厅', lobby)
  console.log('PASS disconnect during training, same-account rejoin and unmodified vanilla wire behavior')
}

async function stop () {
  for (const player of players) player.quit()
  if (server?.pid && !closed) {
    server.stdin.end('stop\n')
    for (let i = 0; !closed && i < 200; i++) await sleep(100)
    if (!closed) { server.kill('SIGKILL'); throw Error('Shutdown timeout') }
    assert.equal(server.exitCode, 0)
    assert.deepEqual(listener(), [])
  }
  assert.doesNotMatch(log, /\bERROR\b|Exception|Practice failed|Preparing practice/)
  if (failure) throw failure
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
run().finally(stop).catch(error => {
  process.exitCode = 1
  console.error(error, log.slice(-1200))
}).finally(() => {
  if (cwd && (!server?.pid || closed)) fs.rmSync(cwd, { recursive: true, force: true })
})
