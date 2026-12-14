// Synthetic Paper snapshot -> offline import -> private Minestom -> completed trade -> restart.
const assert = require('node:assert/strict')
const { spawn, execFileSync } = require('node:child_process')
const { randomBytes, randomUUID } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../../..')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const port = 26280
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const tag = 'Imp' + randomBytes(4).toString('hex')
const bots = new Set()
let server, cwd, scratch, interrupted

async function wait (check, what, timeout = 15000) {
  const until = Date.now() + timeout
  while (true) {
    if (interrupted || server.error) throw interrupted || server.error
    if (!server.stopping && server.closed) throw Error('Unexpected server exit')
    const result = check()
    if (result) return result
    if (Date.now() > until) throw Error(`Timeout waiting for ${what}`)
    await sleep(25)
  }
}

async function start () {
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
    JAVA_OPTS: '-Djava.awt.headless=true', CRAFTOV_CONTENT: path.join(root, 'build/world-content'),
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '1'
  } })
  const run = { child, log: '' }
  server = run
  child.once('error', error => { run.error = error })
  child.once('close', () => { run.closed = true })
  child.stdin.on('error', error => { run.error = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => { run.log = (run.log + text).slice(-12000) })
  }
  await wait(() => run.log.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`)), 'own listener', 45000)
}

async function stop () {
  server.stopping = true
  server.child.stdin.write('stop\n')
  await wait(() => server.closed && !bots.size, 'shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
}

async function login (suffix) {
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, username: tag + suffix, version: '1.21.11',
    auth: 'offline', viewDistance: 'tiny', logErrors: false })
  bots.add(bot)
  bot.lines = []
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.once('end', () => bots.delete(bot))
  bot.on('error', error => { bot.failure = error })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  await message(bot, '独立测试档案', 0)
  assert.match(bot._client.uuid, /^[a-f0-9-]{36}$/i)
  bot.file = path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')
  return bot
}

const profile = bot => JSON.parse(fs.readFileSync(bot.file, 'utf8'))
const book = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/market.json'), 'utf8'))
const valid = (bot, check) => { if (bot.failure) throw bot.failure; return check() }
const message = (bot, value, from) => wait(() => valid(bot, () => bot.lines.slice(from).some(line => line.includes(value))), value)
function ask (bot, command, value) {
  const from = bot.lines.length
  bot.chat('/cv market ' + command)
  return message(bot, value, from)
}
const uuid = suffix => nameToMcOfflineUUID(tag + suffix)
const read = file => JSON.parse(fs.readFileSync(file, 'utf8'))

async function exercise () {
  fs.accessSync(launcher, fs.constants.X_OK)
  fs.mkdirSync(path.join(root, 'build'), { recursive: true })
  scratch = fs.mkdtempSync(path.join(root, 'build/offline-bot-'))
  const players = path.join(scratch, 'paper/players')
  const market = path.join(scratch, 'paper/market.json')
  cwd = path.join(scratch, 'published')
  fs.mkdirSync(players, { recursive: true })
  const originals = new Map()
  function seed (file, value) {
    const text = JSON.stringify(value)
    fs.writeFileSync(file, text, { flag: 'wx' })
    originals.set(file, text)
  }
  for (const suffix of ['S', 'B']) {
    seed(path.join(players, uuid(suffix) + '.json'), {
      uuid: uuid(suffix), name: tag + suffix, money: 100000, level: 8, points: 137,
      // An existing legacy file without a starter flag must not receive another grant.
      receivedStarter: suffix === 'B' ? undefined : true,
      briefed: true, tutorialDone: true, stash: [], loadout: {}, secure: [], mailbox: [],
      stats: { raids: 17 }, extension: { keep: [42, null] }
    })
  }
  const id = 'ab5721'
  const listing = { id, seller: uuid('S'), sellerName: tag + 'S', item: { id: 'gold_bar', uid: randomUUID(), amount: 1, future: { key: 'retained' } },
    price: 50000, created: Date.now(), expires: Date.now() + 86400000 }
  seed(market, { version: 1, listings: [listing], reference: { gold_bar: 55000 }, history: { gold_bar: [53000, 55000] },
    virtualSales: {}, virtualDay: -1, extension: { keep: 'market' } })
  const migrate = (...args) => JSON.parse(execFileSync('python3', ['-B', path.join(__dirname, 'import_paper.py'),
    '--players', players, '--market', market, '--target', cwd, ...args], { encoding: 'utf8' }))
  const preview = migrate('--check')
  assert.equal(preview.published, false)
  assert(!fs.existsSync(cwd))
  const done = migrate('--publish', '--expect-sha256', preview.sourceSha256)
  assert.equal(done.outputSha256, preview.outputSha256)
  assert.deepEqual(read(path.join(cwd, 'import-report.json')), previewWithoutFlag(preview))
  assert.equal(book().revision, 1)
  assert.deepEqual(book().listings[id], listing)
  console.log('PASS explicit preflight and exclusive publication, identical SHA-256 and original listing')
  await start()
  const buyer = await login('B')
  assert.equal(buyer._client.uuid, uuid('B'))
  assert.equal(profile(buyer).money, 100000)
  assert.deepEqual(profile(buyer).stash, [])
  await ask(buyer, `buy ${id}`, '已存入仓库')
  const seller = await login('S')
  assert.equal(profile(seller).money, 147500)
  assert.equal(profile(buyer).money, 50000)
  assert.deepEqual(profile(buyer).stash, [listing.item])
  assert.equal(Object.keys(book().listings).length, 0)
  assert.equal(book().revision, 2)
  assert.deepEqual(book().extension, { keep: 'market' })
  console.log('PASS imported Paper order bought once, offline seller paid 47500 and item extensions retained')
  await stop()
  await start()
  const [again, paid] = await Promise.all([login('B'), login('S')])
  assert.equal(profile(paid).stats.market_sales, 1)
  assert.equal(profile(paid).money, 147500)
  assert.equal(profile(again).money, 50000)
  assert.equal(profile(again).stats.raids, 17)
  assert.equal(profile(again).points, 137)
  assert.deepEqual(profile(again).loadout, {})
  assert.deepEqual(profile(again).extension, { keep: [42, null] })
  assert.deepEqual(profile(again).stash, [listing.item])
  assert.deepEqual(book().listings, {})
  await stop()
  for (const [file, text] of originals) assert.equal(fs.readFileSync(file, 'utf8'), text)
  console.log('PASS restart without duplicate payout, starter inventory or source changes')
}
function previewWithoutFlag ({ published, ...report }) { return report }
for (const sig of ['SIGINT', 'SIGTERM']) process.on(sig, () => { interrupted = Error(sig) })
exercise().catch(error => {
  process.exitCode = 1
  console.error(error, [...bots].map(bot => bot.lines.slice(-5)), server?.log)
}).finally(async () => {
  for (const bot of bots) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (scratch) fs.rmSync(scratch, { recursive: true, force: true })
})
