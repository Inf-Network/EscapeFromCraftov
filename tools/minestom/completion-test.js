// Run with the installed distribution and local map templates. No external server is used.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const port = Number(process.env.PORT || 26304)
assert([26304, 27102].includes(port))
function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}
const prefix = 'p' + randomBytes(6).toString('hex')
const clients = new Set()
let sequence = 0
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

async function start () {
  assert(!server || server.closed)
  assert.deepEqual(listener(), [])
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '4', CRAFTOV_RECONNECT_SECONDS: '5',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: path.join(root, 'build/world-content')
  } })
  const run = { child, log: '', stdout: '' }
  server = run
  child.once('close', () => { run.closed = true })
  child.on('error', error => { run.error = error })
  child.stdin.on('error', error => { run.error = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', data => {
      run.log = (run.log + data).slice(-5000)
      if (stream === child.stdout) run.stdout += data
    })
  }
  await wait(() => run.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`)), 'own server', 45000)
}

async function stop () {
  server.stopping = true
  const child = server.child
  child.stdin.write('stop\n')
  await wait(() => server.closed && !clients.size, 'shutdown', 30000)
  assert.equal(child.exitCode, 0)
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
  bot.responses = new Map()
  bot._client.on('declare_commands', tree => { bot.tree = tree })
  bot._client.on('tab_complete', result => {
    if (bot.responses.has(result.transactionId)) bot.failure = Error('duplicate answer ' + result.transactionId)
    bot.responses.set(result.transactionId, result)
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
    bot.chat(cmd)
    return bot.expect(text, from)
  }
  bot.profile = () => JSON.parse(fs.readFileSync(file(suffix), 'utf8'))
  await bot.expect('独立测试档案')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

async function complete (bot, text) {
  const transactionId = ++sequence
  bot._client.write('tab_complete', { transactionId, text })
  const reply = await wait(() => {
    if (bot.failure) throw bot.failure
    return bot.responses.get(transactionId)
  }, 'completion ' + text, 3000)
  const start = text.lastIndexOf(' ') + 1
  assert.equal(reply.start, start, text)
  assert.equal(reply.length, text.length - start, text)
  const names = reply.matches.map(m => m.match)
  assert.equal(names.length, new Set(names).size, text)
  return names
}

async function expect (bot, text, names) {
  assert.deepEqual((await complete(bot, text)).sort(), [...names].sort(), text)
}

function checkTree (bot) {
  const { nodes, rootIndex } = bot.tree
  for (const alias of ['craftov', 'cv', 'sdz', 'party', 'squad']) {
    const literal = nodes[rootIndex].children.map(i => nodes[i]).find(node => node.extraNodeData?.name === alias)
    assert(literal, alias)
    const root = literal.flags.has_redirect_node ? nodes[literal.redirectNode] : literal
    assert(root.children.some(i => nodes[i].extraNodeData?.suggestionType === 'minecraft:ask_server'), JSON.stringify(root))
  }
}

async function exercise (a, b, c, d, e) {
  checkTree(a)
  const roots = await complete(a, '/cv ')
  for (const name of ['menu', 'queue', 'deploy', 'tasks', 'market', 'party', 'status']) assert(roots.includes(name), name)
  for (const name of ['ui', 'items', 'give', 'instances', 'event', 'mod', 'editor']) assert(!roots.includes(name), name)
  await expect(a, '/craftov QUE', ['queue'])
  await expect(a, '/cv ui ', [])
  await expect(a, '/cv ui abc', [])
  await expect(a, '/cv queue ', ['chiyuan', 'proving', 'rustport'])
  await expect(a, '/sdz deploy ChI', ['chiyuan'])
  await expect(a, '/cv queue CHIYUAN ', ['CONFIDENTIAL', 'SECRET'])
  await expect(a, '/cv deploy proving n', ['NORMAL'])
  await expect(a, '/cv queue invalid ', [])
  await expect(a, '/cv queue chiyuan normal ', [])
  await expect(a, '/cv queue proving normal ', ['solo', 'trio', 'ranked'])
  await expect(a, '/cv queue proving NORMAL TRIO ', ['casual', 'ranked'])
  await expect(a, '/cv queue proving NORMAL trio ranked ', ['fill', 'nofill'])
  await expect(a, '/cv queue proving normal ranked ', [])
  await expect(a, '/cv queue proving normal solo casual ', [])
  await expect(a, '/cv fov ', ['ok'])
  await expect(a, '/cv quote ', ['NORMAL', 'CONFIDENTIAL', 'SECRET'])
  await expect(a, '/cv insurance o', ['on', 'off'])
  await expect(a, '/cv market s', ['search'])
  await expect(a, '/cv market search 星光', [])
  await expect(a, '/cv party invite 星光', [])
  await expect(a, '/cv  quote  se', ['SECRET'])
  await expect(a, 'cv quote con', ['CONFIDENTIAL'])
  await expect(a, '/cv guide ', ['1', '2', '3', 'start', 'skip'])
  await expect(a, '/cv fov 70 ', [])
  await expect(a, '/cv season ', ['claim'])
  await expect(a, '/cv escort create 2', ['20000', '250000'])
  console.log('PASS command tree, aliases, ranges, map tiers, queue modes and public commands')

  await expect(a, '/party ', ['invite', 'accept', 'kick', 'leave'])
  await expect(a, '/squad inv', ['invite'])
  await expect(a, '/cv party ki', ['kick'])
  await expect(a, '/party accept ', [])
  await expect(a, '/cv party invite ', [b.username, c.username, d.username, e.username])
  await expect(a, '/squad invite ' + b.username.toUpperCase(), [b.username])
  await a.ask('/party invite ' + b.username, '已发出邀请')
  await b.ask('/squad accept', '已加入小队')
  await expect(a, '/cv party kick ', [b.username])
  await expect(a, '/party invite ', [c.username, d.username, e.username])
  await expect(b, '/party invite ', [])
  await expect(b, '/party kick ', [])
  await expect(a, '/cv queue proving NORMAL ', ['trio', 'ranked'])
  await a.ask('/cv party invite ' + c.username, '已发出邀请')
  await c.ask('/party accept', '已加入小队')
  await expect(a, '/squad invite ', [])
  await expect(a, '/party kick ', [b.username, c.username])
  await expect(d, '/party invite ', [e.username])
  await a.ask('/squad kick ' + c.username, '已移出队员')
  await expect(a, '/party kick ', [b.username])
  await c.ask('/cv range', '已进入个人靶场')
  await expect(c, '/cv party invite ', [])
  await expect(c, '/cv que', [])
  await expect(c, '/cv le', ['leave'])
  await expect(d, '/party invite ', [e.username])
  await c.ask('/cv leave', '原配装已恢复')
  await expect(d, '/party invite ', [c.username, e.username])
  console.log('PASS party eligibility, full and non-leader rosters, removal and private practice')

  await a.ask('/cv queue proving NORMAL', '已加入匹配')
  await expect(a, '/party kick ', [])
  await expect(a, '/party invite ', [])
  await expect(a, '/cv can', ['cancel'])
  await a.expect('· proving · 小队')
  await b.expect('· proving · 小队')
  await expect(a, '/cv party kick ', [])
  await expect(a, '/cv vit', ['vitals'])
  await expect(d, '/squad invite ', [c.username, e.username])
  await c.ask('/cv queue proving NORMAL', '已加入匹配')
  await expect(d, '/party invite ', [c.username, e.username])
  await expect(c, '/party ', [])
  await d.ask('/party invite ' + c.username, '已发出邀请')
  await expect(c, '/party ', ['accept'])
  await expect(c, '/cv party ', ['accept'])
  await expect(c, '/squad invite ', [])
  await expect(c, '/party kick ', [])
  await c.expect('· proving · 小队')
  assert(a.profile().activeRaid && c.profile().activeRaid)
  assert.notEqual(a.profile().activeRaid, c.profile().activeRaid)
  for (const bot of [a, b, c]) {
    await expect(bot, '/party invite ', [])
    await expect(bot, '/cv party kick ', [])
  }
  await expect(d, '/party invite ', [e.username])
  await expect(d, '/party invite ' + c.username, [])
  await c.ask('/cv leave confirm', '已放弃本次行动')
  await wait(() => !c.profile().activeRaid, 'settlement')
  await sleep(350)
  await expect(d, '/party invite ', [c.username, e.username])
  for (const bot of [a, b]) await bot.ask('/cv leave confirm', '已放弃本次行动')
  await wait(() => !a.profile().activeRaid && !b.profile().activeRaid, 'both back in lobby')
  e.quit()
  await wait(() => !clients.has(e), 'quit')
  await expect(d, '/party invite ', [c.username])
  await Promise.all([expect(d, '/cv qu', ['queue', 'quote']), expect(d, '/party invite ', [c.username]), expect(d, '/cv ui ', [])])
  for (const bot of clients) if (bot.failure) throw bot.failure
  console.log('PASS queue lock, two simultaneous raids, lobby isolation and post-settlement visibility')
}

async function run () {
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/completion-'))
  fs.mkdirSync(path.dirname(file('a')), { recursive: true })
  const suffixes = ['a', 'b', 'c', 'd', 'e']
  for (const suffix of suffixes) {
    const name = prefix + suffix
    fs.writeFileSync(file(suffix), JSON.stringify({ name, uuid: nameToMcOfflineUUID(name), receivedStarter: true,
      briefed: true, tutorialDone: true, level: 8, money: 150000, loadout: {}, stash: [] }), { flag: 'wx' })
  }
  await start()
  await exercise(...await Promise.all(suffixes.map(login)))
  await stop()
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => bot.lines.slice(-6)), server?.log)
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
