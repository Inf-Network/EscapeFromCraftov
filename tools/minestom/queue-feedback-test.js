// Private queue and deployment status on a temporary loopback server with synthetic profiles.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { randomBytes, createHash } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const port = 26404
const prefix = 'qf' + randomBytes(4).toString('hex')
const clients = new Set()
const nbt = fromBot('prismarine-nbt')
let cwd, server, interrupted

async function wait (check, what, timeout = 16000) {
  const until = Date.now() + timeout
  while (true) {
    if (interrupted) throw interrupted
    if (server.error) throw server.error
    if (!server.stopping && server.closed) throw Error('unexpected server exit')
    const value = check()
    if (value) return value
    if (Date.now() > until) throw Error(`timeout: ${what}`)
    await sleep(35)
  }
}

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

const zip = path.join(root, 'build/minestom/pack/craftov.zip')
const sha1 = createHash('sha1').update(fs.readFileSync(zip)).digest('hex')
// This is only the pack offer. The bots inspect the local ZIP and simulate status replies.
const packURL = `http://127.0.0.1:${port}/craftov.zip`
async function start () {
  assert.deepEqual(listener(), [])
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    CRAFTOV_PACK_URL: packURL, CRAFTOV_PACK_SHA1: sha1, CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '9', CRAFTOV_MAX_SQUADS: '4',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: path.join(root, 'build/world-content')
  } })
  const run = { child, log: '', stdout: '' }
  server = run
  child.once('close', () => { run.closed = true })
  child.on('error', error => { run.error = error })
  child.stdin.on('error', error => { run.error = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', data => {
      run.log += data
      if (stream === child.stdout) run.stdout += data
    })
  }
  await wait(() => run.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`)), 'own server', 45000)
}

async function stop () {
  server.stopping = true
  for (const bot of clients) bot.quit()
  await wait(() => !clients.size, 'logout')
  server.child.stdin.write('stop\n')
  await wait(() => server.closed, 'shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
  const errors = server.log.split('\n').filter(line => line.includes(' ERROR ')).map(line => line.split(' - ').at(-1))
  assert.deepEqual(errors, [])
  assert.deepEqual(listener(), [])
}

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(prefix + suffix) + '.json')
}

async function login (suffix) {
  assert.deepEqual(listener(), [`p${server.child.pid}`, `n127.0.0.1:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  bot.lines = []
  bot.bars = new Map()
  bot.actions = []
  bot.phases = []
  bot.frames = 0
  bot.raidTitles = []
  bot._client.on('boss_bar', p => {
    if (p.action === 1) bot.bars.delete(p.entityUUID)
    if (p.title) {
      const title = JSON.stringify(nbt.simplify(p.title))
      bot.bars.set(p.entityUUID, title)
      if (title.includes('betterhud:compass_craftov_compass') && title.includes('小队')) bot.raidTitles.push(title)
    }
  })
  bot._client.on('action_bar', p => bot.actions.push(plain(nbt.simplify(p.text))))
  bot._client.on('custom_payload', ({ channel, data }) => {
    if (suffix !== 'a' && suffix !== 'd') return
    if (channel === 'craftov:hello') bot._client.write('custom_payload', { channel, data: Buffer.from([1]) })
    if (channel === 'craftov:state') bot.phases.push(data[0])
    if (suffix === 'd' && channel === 'craftov:hud_offer' && data[0] === 1) {
      bot._client.write('custom_payload', { channel: 'craftov:hud_ack', data: Buffer.from([1]) })
      bot._client.write('custom_payload', { channel: 'craftov:hud_caps', data: Buffer.from([2]) })
    }
    if (channel === 'craftov:hud' && data[0] === 2) bot.frames++
  })
  bot._client.on('add_resource_pack', ({ uuid }) => {
    for (const result of suffix === 'a' ? [3, 4, 0] : [1]) bot._client.write('resource_pack_receive', { uuid, result })
  })
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.once('end', () => clients.delete(bot))
  bot.on('error', error => { bot.failure = error })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  bot.expect = (text, from = 0) => wait(() => {
    if (bot.failure) throw bot.failure
    assert(clients.has(bot), `disconnected: ${username}`)
    return bot.lines.slice(from).find(line => line.includes(text))
  }, `${username} ${text}`)
  bot.ask = (cmd, text) => {
    const from = bot.lines.length
    bot.chat('/cv ' + cmd)
    return bot.expect(text, from)
  }
  bot.profile = () => JSON.parse(fs.readFileSync(file(suffix), 'utf8'))
  await bot.expect('独立测试档案')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

function plain (value) {
  if (!value) return ''
  if (typeof value === 'string') return value
  if (Array.isArray(value)) return value.map(plain).join('')
  return plain(value.text) + plain(value.extra)
}

function seed (suffix) {
  const name = prefix + suffix
  const loadout = suffix === 'd' ? { 3: { id: 'gold_bar', amount: 1 } } : {}
  fs.writeFileSync(file(suffix), JSON.stringify({ name, uuid: nameToMcOfflineUUID(name), money: 100000, level: 9,
    receivedStarter: true, briefed: true, tutorialMask: 1, guideMuted: suffix !== 'a', loadout }), { flag: 'wx' })
}

const guide = bot => [...bot.bars.values()].some(name => name.includes('下一站'))
const waiting = line => /匹配中|正在部署|已取消匹配/.test(line)
const remaining = line => Number(line.match(/(\d+)秒出发/)[1])
async function status (bot, part) {
  return wait(() => {
    if (bot.failure) throw bot.failure
    const last = bot.actions.at(-1)
    return last?.includes(part) && last
  }, `${bot.username} ${part}`, 4000)
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  assert(fs.statSync(path.join(root, 'build/world-content/templates/craftov_lobby/region')).isDirectory())
  assert.equal(fs.readFileSync(zip + '.sha1', 'utf8').trim(), sha1)
  cwd = fs.mkdtempSync(path.join(root, 'build/queue-feedback-'))
  fs.mkdirSync(path.dirname(file('a')), { recursive: true })
  const names = ['a', 'b', 'c', 'd', 'e']
  names.forEach(seed)
  await start()
  const [a, b, c, d, e] = await Promise.all(names.map(login))
  await wait(() => guide(a), 'guide before matchmaking')
  await a.ask(`party invite ${b.username}`, '已发出邀请')
  await b.ask('party accept', '已加入小队')
  await a.ask('queue proving NORMAL trio ranked fill', '自动补位')
  const first = await status(a, '试验场 常规  2人 1/4队')
  assert(first.includes('匹配中 00:00') && first.includes('/cv cancel'))
  await status(b, '2人 1/4队')
  assert(!guide(a))
  await status(a, '匹配中 00:02')
  await c.ask('queue proving NORMAL trio casual fill', '自动补位')
  const joined = await status(c, '3人 1/4队')
  assert(joined.includes('匹配中 00:00') && remaining(joined) < remaining(first))
  await status(a, '3人 1/4队')
  await d.ask('queue proving CONFIDENTIAL', '已加入匹配')
  await status(d, '试验场 机密  1人 1/4队')
  await d.ask('cancel', '已取消匹配')
  await status(d, '已取消匹配')
  assert.equal(d.profile().money, 100000)
  assert(!d.profile().activeRaid)
  await d.ask('queue rustport NORMAL', '已加入匹配')
  await status(d, '锈港 常规  1人 1/4队')
  await d.ask('cancel', '已取消匹配')
  await d.ask('queue proving NORMAL solo casual', '已加入匹配')
  await Promise.all([a, b, c, d].map(bot => status(bot, '4人 2/4队')))
  assert(!e.actions.some(waiting))
  console.log('PASS private map/tier counts, fill and fixed teams, different personal and shared clocks', first, joined)

  const beforeCancel = remaining(c.actions.at(-1))
  await b.ask('cancel', '已取消匹配')
  await Promise.all([a, b].map(bot => status(bot, '已取消匹配')))
  await wait(() => guide(a), 'guide restored on party cancellation')
  const refreshed = await status(c, '2人 2/4队')
  assert(remaining(refreshed) > beforeCancel)
  await d.ask('cancel', '已取消匹配')
  await status(c, '1人 1/4队')
  await c.ask('cancel', '已取消匹配')
  await a.ask('queue proving NORMAL', '已加入匹配')
  await status(a, '匹配中 00:00')
  await status(b, '匹配中 00:00')
  b.quit()
  await wait(() => !clients.has(b), 'member disconnected')
  await status(a, '已取消匹配')
  await wait(() => guide(a), 'guide restored after disconnect')
  const again = await login('b')
  await again.ask('status', '大厅')
  console.log('PASS oldest party withdrawal, refresh, cancellation by member, requeue, disconnect and guide restore', refreshed)

  const from = a.actions.length
  await a.ask('queue proving NORMAL', '已加入匹配')
  await status(a, '1人 1/4队')
  await status(a, '匹配中 00:01')
  await a.expect('行动 #')
  const sequence = a.actions.slice(from)
  const deploying = sequence.find(line => line.includes('正在部署'))
  assert(deploying?.includes('试验场 常规 · 地图准备中 00:00'), sequence)
  assert(!deploying.includes('cancel'))
  assert(sequence.some(line => line.includes('1秒出发')))
  await wait(() => a.phases.at(-1) === 2 && a.raidTitles.length && a.bars.size === 1 && !guide(a), 'raid HUD')
  const titles = a.raidTitles.length
  const after = a.actions.length
  await sleep(1200)
  // The matched atlas puts squad and clock in the graphic title rather than the action bar.
  assert(a.raidTitles.length > titles)
  assert(a.raidTitles.slice(titles).every(t => t.includes('试验场') && !t.includes('大厅 · 干员')))
  assert.equal(a.bars.size, 1)
  assert(!a.actions.slice(after).some(line => waiting(line) || !line))
  assert(!again.actions.some(waiting) && !e.actions.some(waiting))
  assert.deepEqual(a.phases, [0, 1, 0, 1, 0, 1, 2])
  await a.ask('leave confirm', '行动结算')
  await wait(() => guide(a) && a.phases.at(-1) === 0, 'lobby guide after settlement')
  assert(!a.actions.slice(after).some(waiting))
  console.log('PASS deployment replaces cancellation, raid HUD and lobby guide remain intact', deploying)
  // Start a second match at capacity, with both native and negotiated HUDs.
  const full = [a, again, c, d]
  const starts = full.map(bot => bot.lines.length)
  const markers = full.map(bot => bot.actions.length)
  await Promise.all(full.slice(0, 3).map(bot => bot.ask('queue proving NORMAL', '已加入匹配')))
  await status(c, '3人 3/4队')
  await d.ask('queue proving NORMAL', '已加入匹配')
  await Promise.all(full.map((bot, i) => bot.expect('行动 #', starts[i])))
  await wait(() => d.frames >= 3 && again.bars.size === 1, 'negotiated and native HUDs')
  assert.equal(d.bars.size, 0)
  assert.equal(new Set(full.map(bot => bot.profile().activeRaid)).size, 1)
  for (const [i, bot] of full.entries()) {
    const updates = bot.actions.slice(markers[i])
    const ready = updates.findIndex(line => line.includes('正在部署'))
    assert(ready >= 0 && !updates.slice(ready + 1).some(waiting), updates)
    assert(!updates.some(line => line.includes('1秒出发')), 'capacity should launch without timeout')
  }
  assert(!e.actions.some(waiting))
  console.log('PASS full pool launches immediately with vanilla and INF HUDs and no late queue messages')
  await stop()
  console.log('PASS clean shutdown on loopback', port)
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => [bot.username, bot.lines.slice(-3), bot.actions.slice(-5), bot.failure]), server?.log.slice(-3500))
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
