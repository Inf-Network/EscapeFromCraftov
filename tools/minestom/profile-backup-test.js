// Run after :platform:minestom:installDist. All hosts and drill roots live under this run's private directory.
const assert = require('node:assert/strict')
const { spawn, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib/*')
const java = ['-Djava.awt.headless=true', '-cp', lib]
const port = 26282
const tag = 'Zip' + randomBytes(4).toString('hex')
const clients = new Set()
const working = fs.mkdtempSync(path.join(root, 'build/backup-drill-'))
const original = path.join(working, 'source')
const copy = path.join(working, 'copy')
const env = { PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: working, TMPDIR: working, LANG: 'en_US.UTF-8' }
let server, interrupted

async function wait (check, what, timeout = 16000) {
  const until = Date.now() + timeout
  while (true) {
    if (interrupted || server.error) throw interrupted || server.error
    if (!server.stopping && !server.expectMissingMarket && server.closed) throw Error('Unexpected server exit')
    const value = check()
    if (value) return value
    if (Date.now() > until) throw Error(`Timeout waiting for ${what}`)
    await sleep(30)
  }
}

async function start (cwd, enabled = true, expectMissingMarket = false) {
  assert(!server || server.closed)
  const child = spawn('java', [...java, 'net.infnetwork.snowball.craftov.minestom.Server'], { cwd, env: {
    ...env, CRAFTOV_CONTENT: path.join(root, 'build/world-content'), CRAFTOV_AUTH: 'local',
    CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '1', CRAFTOV_BACKUP_ENABLED: String(enabled),
    CRAFTOV_BACKUP_FIRST_DELAY_MINUTES: expectMissingMarket ? '10' : '0', CRAFTOV_BACKUP_KEEP_DAILY: '1', CRAFTOV_BACKUP_KEEP_SHUTDOWN: '1'
  } })
  const run = { cwd, child, log: '', stdout: '', expectMissingMarket }
  server = run
  child.once('close', () => { run.closed = true })
  child.on('error', error => { run.error = error })
  child.stdin.on('error', error => { run.error = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => {
      run.log = (run.log + text).slice(-5000)
      if (stream === child.stdout) run.stdout += text
    })
  }
  const ready = () => run.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`))
  if (!expectMissingMarket) return wait(ready, 'own listener', 45000)
  await wait(() => run.closed || ready(), 'startup rejection', 45000)
  assert(!ready() && run.closed, 'missing market must prevent service startup')
  assert.equal(child.signalCode, null)
  assert.notEqual(child.exitCode, 0)
  assert.match(run.log, /Missing market\.json at startup/)
  assert(run.log.includes(path.basename(backups('shutdown')[0])), run.log)
}

async function stop () {
  server.stopping = true
  server.child.stdin.write('stop\n')
  await wait(() => server.closed && !clients.size, 'shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
}

async function login (suffix) {
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, username: tag + suffix, auth: 'offline',
    version: '1.21.11', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  const lines = []
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') lines.push(line) })
  bot.once('end', () => clients.delete(bot))
  bot.on('error', error => { bot.failure = error })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  bot.ask = (command, message) => {
    const from = lines.length
    if (command) bot.chat('/cv ' + command)
    return wait(() => {
      if (bot.failure) throw bot.failure
      return lines.slice(from).some(line => line.includes(message))
    }, message)
  }
  await bot.ask(null, '独立测试档案')
  assert.match(bot._client.uuid, /^[a-f0-9-]{36}$/i)
  bot.relative = 'minestom-data/players/' + bot._client.uuid + '.json'
  bot.file = path.join(server.cwd, bot.relative)
  bot.profile = () => JSON.parse(fs.readFileSync(bot.file))
  return bot
}

function seed (bot, stash) {
  assert(server.closed && server.cwd === original)
  fs.writeFileSync(bot.file, JSON.stringify({ ...bot.profile(), level: 5, money: 10000, stash, future: { retained: true } }))
}
const market = 'minestom-data/market.json'
const book = () => JSON.parse(fs.readFileSync(path.join(server.cwd, market)))
function backups (kind) {
  const folder = path.join(server.cwd, 'minestom-data/backups')
  if (!fs.existsSync(folder)) return []
  return fs.readdirSync(folder).filter(n => n.endsWith(`-${kind}.zip`)).map(n => path.join(folder, n))
}
function restore (archive, to) {
  const message = execFileSync('java', [...java, 'net.infnetwork.snowball.craftov.storage.RestoreDrill', archive, to],
    { cwd: working, env, encoding: 'utf8' })
  assert(message.includes('已校验并恢复 2 份档案'))
}

async function run () {
  fs.accessSync(path.join(root, 'build/world-content/maps/proving.yml'))
  fs.mkdirSync(original)
  await start(original, false)
  const first = await login('S'), second = await login('B')
  await stop()
  assert(!fs.existsSync(path.join(original, 'minestom-data/backups')))
  const stack = { id: 'screws', amount: 2, future: { serial: 42 } }
  seed(first, [stack, stack])
  seed(second, [])
  await start(original)
  const daily = await wait(() => backups('auto')[0], 'automatic backup')
  const early = path.join(working, 'daily')
  restore(daily, early)
  assert.deepEqual(fs.readFileSync(path.join(early, first.relative)), fs.readFileSync(first.file))
  assert(!fs.existsSync(path.join(early, market)))
  console.log('PASS opt-out and live daily snapshot of both synthetic players')

  const seller = await login('S'), buyer = await login('B')
  await seller.ask('market list 1 500', '已上架')
  const sold = Object.keys(book().listings)[0]
  await seller.ask('market list 1 500', '已上架')
  const remaining = Object.keys(book().listings).find(id => id !== sold)
  assert(remaining)
  const baseline = seller.profile().money
  await seller.ask('queue proving NORMAL', '· proving · 小队')
  await buyer.ask(`market buy ${sold}`, '已存入仓库')
  assert(seller.profile().activeRaid)
  await stop()
  assert.equal(seller.profile().money, baseline + 475)
  assert(!seller.profile().deployment && !seller.profile().activeRaid)
  assert.equal(seller.profile().mail.length, 1)
  assert.equal(buyer.profile().money, 9500)
  assert.deepEqual(buyer.profile().stash, [stack])
  assert.deepEqual(Object.keys(book().listings), [remaining])
  assert.equal(backups('shutdown').length, 1)
  const finalZip = backups('shutdown')[0]
  restore(finalZip, copy)
  const files = [seller.relative, buyer.relative, market]
  const before = files.map(name => fs.readFileSync(path.join(original, name)))
  assert.deepEqual(files.map(name => fs.readFileSync(path.join(copy, name))), before)
  console.log('PASS shutdown archive includes the final refund, market payout and remaining order byte for byte')

  await start(copy)
  const copySeller = await login('S'), copyBuyer = await login('B')
  await copyBuyer.ask(`market buy ${sold}`, '商品不存在')
  await copyBuyer.ask(`market buy ${remaining}`, '已存入仓库')
  await copyBuyer.ask(`market buy ${remaining}`, '商品不存在')
  await stop()
  assert.equal(copySeller.profile().money, baseline + 950)
  assert.equal(copySeller.profile().stats.market_sales, 2)
  assert.equal(copySeller.profile().mail.length, 1)
  assert.deepEqual(copySeller.profile().future, { retained: true })
  assert.equal(copyBuyer.profile().money, 9000)
  assert.deepEqual(copyBuyer.profile().stash, [stack, stack])
  assert.deepEqual(book().listings, {})
  const cleared = path.join(working, 'cleared')
  restore(backups('shutdown')[0], cleared)
  assert.deepEqual(fs.readFileSync(path.join(cleared, market)), fs.readFileSync(path.join(copy, market)))
  assert.deepEqual(files.map(name => fs.readFileSync(path.join(original, name))), before)
  console.log('PASS isolated boot, no repeated compensation, duplicate purchase refused and source unchanged')

  await start(original)
  await stop()
  assert.deepEqual(backups('auto'), [daily])
  assert.equal(backups('shutdown').length, 1)
  assert(!fs.existsSync(finalZip))
  console.log('PASS restart respects the daily interval and rotates only the shutdown copy')

  // Keep both players and lose only the market. The daily archive predates the first order.
  assert(server.closed && server.cwd === original)
  fs.renameSync(path.join(original, market), path.join(working, 'saved-market.json'))
  fs.renameSync(daily, path.join(path.dirname(daily), 'craftov-20000101-000000-000-auto.zip'))
  const history = () => [...backups('auto'), ...backups('shutdown')].map(file => [file, fs.readFileSync(file)])
  const saved = history()
  for (const enabled of [true, false]) {
    await start(original, enabled, true)
    assert(!fs.existsSync(path.join(original, market)))
    assert(!fs.existsSync(path.join(original, 'minestom-data/market.pending')))
    assert.deepEqual(history(), saved)
    assert.deepEqual(files.slice(0, 2).map(name => fs.readFileSync(path.join(original, name))), before.slice(0, 2))
  }
  console.log('PASS missing market prevents startup before the first check, even with backups disabled')

  const retained = path.join(working, 'retained')
  restore(backups('shutdown')[0], retained)
  assert.deepEqual(files.map(name => fs.readFileSync(path.join(retained, name))), before)
  // These synthetic profiles match the archived book byte for byte. Restore only the missing file.
  fs.copyFileSync(path.join(retained, market), path.join(original, market), fs.constants.COPYFILE_EXCL)
  await start(original)
  const recoveredSeller = await login('S'), recoveredBuyer = await login('B')
  await recoveredBuyer.ask(`market buy ${remaining}`, '已存入仓库')
  await recoveredBuyer.ask(`market buy ${remaining}`, '商品不存在')
  await stop()
  assert.equal(recoveredSeller.profile().money, baseline + 950)
  assert.equal(recoveredBuyer.profile().money, 9000)
  assert.deepEqual(recoveredBuyer.profile().stash, [stack, stack])
  await start(original)
  assert.deepEqual(book().listings, {})
  await stop()
  console.log('PASS restored original order sells once and the empty market survives restart')

  // Keep a valid empty market to test the separate zero-player guard.
  fs.renameSync(path.join(original, 'minestom-data/players'), path.join(working, 'saved-players'))
  const latest = backups('auto')[0]
  fs.renameSync(latest, path.join(path.dirname(latest), 'craftov-20000101-000000-000-auto.zip'))
  const beforeLoss = history()
  await start(original)
  await wait(() => server.log.includes('Refusing empty snapshot'), 'daily backup warning')
  await stop()
  assert(server.log.match(/Refusing empty snapshot/g)?.length >= 2, server.log)
  assert.deepEqual(history(), beforeLoss)
  console.log('PASS missing player data raises daily and shutdown alarms without rotating either archive')
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, server?.log)
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  fs.rmSync(working, { recursive: true, force: true })
})
