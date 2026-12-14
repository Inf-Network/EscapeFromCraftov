// Run both production entry points from the same cwd. Only the roster selects a different store.
const assert = require('node:assert/strict')
const { execFileSync, spawn, spawnSync } = require('node:child_process')
const { createHash, generateKeyPairSync, randomBytes, sign } = require('node:crypto')
const fs = require('node:fs')
const path = require('node:path')
const { createRequire } = require('node:module')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const load = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = load('mineflayer')
const { nameToMcOfflineUUID: uuid } = load('minecraft-protocol/src/datatypes/uuid')
const nbt = load('prismarine-nbt')
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib')
const content = path.join(root, 'build/world-content')
const jvm = ['-Djava.awt.headless=true', '-cp', `${lib}/*`]
const host = '127.0.0.1'
const listener = port => ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn']
const read = file => JSON.parse(fs.readFileSync(file, 'utf8'))
const hash = file => createHash('sha256').update(fs.readFileSync(file)).digest('hex')
const tag = 'Iso' + randomBytes(4).toString('hex')
const seller = tag + 'S', buyer = tag + 'B'
const modes = [
  { key: 'ordinary', port: 26443, money: 30000, rank: 1201, top: tag + 'O', map: 'proving', title: '试验场', price: 800, item: 'screws' },
  { key: 'competition', port: 26453, money: 90000, rank: 1551, top: tag + 'C', map: 'rustport', title: '锈港', price: 1100, item: 'tape' }
]
const keys = new Map([seller, buyer].map(name => [name, generateKeyPairSync('ed25519')]))
const servers = new Set()
let work, interrupted
const base = (cwd, m) => m.key === 'ordinary' ? cwd : path.join(cwd, 'competition')
const file = (cwd, m, ...parts) => path.join(base(cwd, m), 'minestom-data', ...parts)
const account = (cwd, m, name) => file(cwd, m, 'players', uuid(name) + '.json')
const market = (cwd, m) => file(cwd, m, 'market.json')
const stack = m => ({ id: m.item, amount: 2, future: { mode: m.key } })
const archives = (cwd, m, kind) => fs.readdirSync(file(cwd, m, 'backups')).filter(f => f.endsWith(`-${kind}.zip`))
  .map(f => file(cwd, m, 'backups', f))
function snapshot (cwd, m, history = false) {
  const dir = file(cwd, m)
  const files = fs.readdirSync(dir, { recursive: true }).sort().filter(f =>
    (f.startsWith('players/') || f === 'market.json' || (history && f.startsWith('backups/'))) && fs.statSync(path.join(dir, f)).isFile())
  return Object.fromEntries(files.map(f => [f, hash(path.join(dir, f))]))
}
function seed (cwd, m) {
  fs.mkdirSync(file(cwd, m, 'players'), { recursive: true })
  for (const name of [seller, buyer, m.top]) {
    const p = { name, uuid: uuid(name), level: 6, receivedStarter: true, tutorialDone: true, briefed: true,
      money: m.money, rankPoints: name === m.top ? 2000 : name === seller ? m.rank : 400,
      stats: { extracted_value: name === m.top ? 100000000 : 500 }, future: { mode: m.key },
      stash: name === seller ? [stack(m), stack(m)] : [] }
    fs.writeFileSync(account(cwd, m, name), JSON.stringify(p), { flag: 'wx' })
  }
}
function env () { return { PATH: process.env.PATH, HOME: work, TMPDIR: work, LANG: 'en_US.UTF-8' } }
async function wait (s, check, what, timeout = 20000) {
  const end = Date.now() + timeout
  for (;;) {
    if (interrupted || s.failure) throw interrupted || s.failure
    if (s.closed) throw Error('Unexpected server exit ' + s.mode.key)
    const value = check()
    if (value) return value
    if (Date.now() >= end) throw Error(`Timeout: ${s.mode.key} ${what}`)
    await sleep(40)
  }
}
function verify (s) {
  assert(!s.closed && s.child.exitCode == null)
  const opts = { encoding: 'utf8', timeout: 5000 }
  assert.equal(execFileSync('lsof', listener(s.mode.port), opts).trim().replace(/\nf\d+/g, ''),
    `p${s.child.pid}\nn${host}:${s.mode.port}`)
  assert(execFileSync('lsof', ['-a', '-p', s.child.pid, '-d', 'cwd', '-Fn'], opts).split('\n').includes('n' + s.cwd))
}
async function start (cwd, mode) {
  assert.equal(spawnSync('lsof', listener(mode.port)).status, 1, `Busy port ${mode.port}`)
  const options = { ...env(), CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(mode.port), CRAFTOV_CONTENT: content,
    CRAFTOV_WAIT_SECONDS: '1', CRAFTOV_BACKUP_ENABLED: 'true', CRAFTOV_BACKUP_FIRST_DELAY_MINUTES: '0',
    CRAFTOV_BACKUP_KEEP_DAILY: '1', CRAFTOV_BACKUP_KEEP_SHUTDOWN: '1' }
  if (mode.key === 'competition') options.CRAFTOV_TOURNAMENT_ROSTER = path.join(work, 'roster')
  const child = spawn('java', [...jvm, 'net.infnetwork.snowball.craftov.minestom.Server'], { cwd, env: options })
  const s = { child, cwd, mode, log: '', bots: new Set() }
  servers.add(s)
  child.once('close', () => { s.closed = true })
  for (const emitter of [child, child.stdin]) emitter.on('error', error => { s.failure = error })
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', data => { s.log = (s.log + data).slice(-6000) })
  await wait(s, () => s.log.includes(`127.0.0.1:${mode.port} maps=`), 'startup', 45000)
  verify(s)
  assert(fs.existsSync(file(cwd, mode, 'profiles.lock')))
  await wait(s, () => fs.existsSync(file(cwd, mode, 'backups')) && archives(cwd, mode, 'auto').length === 1, 'daily archive')
  return s
}
async function stop (s) {
  if (!s.closed && !s.stopping) {
    s.stopping = true
    s.child.stdin.end('stop\n')
  }
  for (let i = 0; i < 300 && !s.closed; i++) await sleep(100)
  if (!s.closed) {
    s.child.kill('SIGKILL')
    await new Promise(resolve => s.child.once('close', resolve))
  }
  for (const bot of s.bots) bot.quit()
  if (s.failure) throw s.failure
  assert.equal(s.child.exitCode, 0, s.log)
  assert.match(s.log, /stopped successfully/)
  assert.doesNotMatch(s.log, /ERROR|Exception in thread/)
  assert.equal(archives(s.cwd, s.mode, 'shutdown').length, 1)
  assert.equal(spawnSync('lsof', listener(s.mode.port)).status, 1)
}
async function login (s, name, reject = false) {
  verify(s)
  const bot = mineflayer.createBot({ host, port: s.mode.port, username: name, version: '1.21.11', auth: 'offline',
    viewDistance: 'tiny', logErrors: false })
  s.bots.add(bot)
  const lines = [], dialogs = [], channels = []
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') lines.push(line) })
  bot.on('error', error => { if (!s.stopping) s.failure = error })
  bot.on('kicked', reason => { bot.kickReason = JSON.stringify(reason) })
  bot.once('end', () => {
    s.bots.delete(bot)
    if (!reject && !s.stopping) s.failure = Error(`${name} left ${bot.kickReason || ''}`)
  })
  bot._client.on('show_dialog', p => dialogs.push(nbt.simplify(p.dialog.data)))
  bot._client.on('custom_payload', ({ channel, data }) => {
    if (channel === 'craftov:hello') channels.push('hello')
    if (channel !== 'craftov:challenge') return
    channels.push('challenge')
    if (s.mode.key !== 'competition' || reject || data.length !== 49 || data[0] !== 1 ||
        data.subarray(1, 17).toString('hex') !== uuid(name).replaceAll('-', '')) {
      s.failure = Error('Unexpected challenge')
      return
    }
    const bytes = Buffer.concat([Buffer.from('craftov/competition/v1\0', 'ascii'), data])
    bot._client.write('custom_payload', { channel: 'craftov:proof', data: sign(null, bytes, keys.get(name).privateKey) })
  })
  if (reject) {
    await wait(s, () => !s.bots.has(bot), 'unlisted client rejection')
    assert.match(bot.kickReason, /未列入/)
    assert(!fs.existsSync(account(s.cwd, s.mode, name)))
    return
  }
  bot.ask = (command, expected) => {
    const offset = lines.length
    if (command) bot.chat('/cv ' + command)
    return wait(s, () => lines.slice(offset).find(line => line.includes(expected)), `${name} ${command} ${expected}`)
  }
  bot.page = async (command, title) => {
    const offset = dialogs.length
    bot.chat(command)
    return wait(s, () => dialogs.slice(offset).find(d => d.title.text.includes(title)), title)
  }
  await bot.ask(null, '独立测试档案')
  assert.equal(bot._client.uuid, uuid(name))
  assert.deepEqual(channels, s.mode.key === 'competition' ? ['challenge', 'hello'] : ['hello'])
  await bot.ask('competition', s.mode.key === 'competition' ? '比赛设备验证通过' : '比赛尚未开放')
  return bot
}

function action (page, label) {
  const button = page.actions.find(b => b.label === label)
  assert(button, label)
  return button.action.command
}
async function checkBoard (bot, m) {
  await bot.ask('rank', '排位分 ' + m.rank)
  const terminal = await bot.page('/cv', '战术终端')
  let board = await bot.page(action(terminal, '排位战绩'), '排位战绩')
  for (let i = 0; i < 10 && JSON.stringify(board.body).includes('正在读取'); i++) {
    await sleep(200)
    board = await bot.page(action(board, '刷新榜单'), '排位战绩')
  }
  const body = JSON.stringify(board.body)
  assert(!/正在读取|部分档案/.test(body), body)
  assert(body.includes('排位分 ' + m.rank) && body.includes(`2. ${seller} · `), body)
  assert.equal(body.split(`1. ${m.top} · `).length, 3, body)
  assert(!body.includes(modes.find(other => other !== m).top), body)
  await bot.ask('report 1', m.title)
  await bot.ask('report 2', '已记录 1 场')
}
function checkAccounts (cwd, m, sold) {
  const a = read(account(cwd, m, seller)), b = read(account(cwd, m, buyer))
  assert.deepEqual(fs.readdirSync(file(cwd, m, 'players')).sort(), [seller, buyer, m.top].map(n => uuid(n) + '.json').sort())
  for (const [p, name] of [[a, seller], [b, buyer]]) {
    assert.equal(p.uuid, uuid(name))
    assert.deepEqual(p.future, { mode: m.key })
    assert(!p.deployment && !p.activeRaid)
  }
  assert.equal(a.money, m.money - 2 * Math.round(m.price * .02) + sold * (m.price - Math.round(m.price * .05)))
  assert.equal(b.money, m.money - sold * m.price)
  assert.equal(a.stats.market_sales, sold)
  assert.deepEqual(a.stash, [])
  assert.deepEqual(b.stash, Array(sold).fill(stack(m)))
  assert.equal(a.rankPoints, m.rank)
  assert.equal(a.reports.length, 1)
  assert.equal(a.reports[0].map, m.title)
  assert.match(a.reports[0].outcome, /已放弃/)
  assert.equal(a.stats.raids, 1)
  assert.equal(a.stats.deaths, 1)
  const listings = read(market(cwd, m)).listings
  assert.deepEqual(Object.keys(listings), sold === 1 ? [m.remaining] : [])
  if (sold === 1) assert.deepEqual(listings[m.remaining].item, stack(m))
  assert(!fs.existsSync(file(cwd, m, 'market.pending')))
}
async function listAndPlay (s) {
  const m = s.mode
  s.seller = await login(s, seller)
  s.buyer = await login(s, buyer)
  for (let i = 0; i < 2; i++) await s.seller.ask(`market list 1 ${m.price}`, '已上架')
  const listings = Object.values(read(market(s.cwd, m)).listings)
  assert.equal(listings.length, 2)
  for (const listing of listings) {
    assert.equal(listing.price, m.price)
    assert.equal(listing.seller, uuid(seller))
    assert.deepEqual(listing.item, stack(m))
  }
  m.sold = listings[0].id
  m.remaining = listings[1].id
  await s.seller.ask(`queue ${m.map} NORMAL`, `· ${m.map} · 小队`)
  const p = read(account(s.cwd, m, seller))
  assert(p.activeRaid && p.activeRaid === p.deployment.raid && p.deployment.map === m.map)
  await s.seller.ask('leave confirm', '已放弃')
  await checkBoard(s.seller, m)
}
async function trade (s, count) {
  const m = s.mode
  const other = modes.find(o => o !== m)
  const before = snapshot(s.cwd, other, true)
  const id = count === 1 ? m.sold : m.remaining
  await s.buyer.ask('market buy ' + other.remaining, '商品不存在')
  await s.buyer.ask('market buy ' + id, '已存入仓库')
  await s.buyer.ask('market buy ' + id, '商品不存在')
  checkAccounts(s.cwd, m, count)
  assert.deepEqual(snapshot(s.cwd, other, true), before)
}
function restore (source, m, kind, target, expected) {
  const zips = archives(source, m, kind)
  assert.equal(zips.length, 1)
  const result = execFileSync('java', [...jvm, 'net.infnetwork.snowball.craftov.storage.RestoreDrill',
    zips[0], base(target, m)], { cwd: work, env: env(), encoding: 'utf8', timeout: 30000 })
  assert(result.includes('已校验并恢复 3 份档案'), result)
  assert.deepEqual(snapshot(target, m), expected)
}
async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  for (const dir of [path.join(root, 'build'), lib, content]) assert.equal(fs.realpathSync(dir), dir)
  fs.accessSync(path.join(lib, 'minestom.jar'))
  for (const m of modes) {
    fs.accessSync(path.join(content, 'maps', m.map + '.yml'))
    assert.equal(spawnSync('lsof', listener(m.port)).status, 1, `Busy port ${m.port}`)
  }
  work = fs.mkdtempSync(path.join(root, 'build/mode-separation-'))
  assert.match(execFileSync('java', ['-Djava.awt.headless=true', '--version'], { env: env(), encoding: 'utf8' }), /\b25[ .]/)
  const source = path.join(work, 'source'), daily = path.join(work, 'daily'), copy = path.join(work, 'copy')
  fs.writeFileSync(path.join(work, 'roster'), [...keys].map(([name, pair]) =>
    `${uuid(name)} ${pair.publicKey.export({ type: 'spki', format: 'der' }).toString('base64')}\n`).join(''), { flag: 'wx' })
  for (const m of modes) {
    seed(source, m)
    m.initial = snapshot(source, m)
  }
  // Both processes hold locks concurrently. The second listener must be able to start in the same cwd.
  const ordinary = await start(source, modes[0])
  assert(!fs.existsSync(file(source, modes[1], 'profiles.lock')))
  const originalDaily = hash(archives(source, modes[0], 'auto')[0])
  const event = await start(source, modes[1])
  verify(ordinary)
  await login(event, modes[0].top, true)
  console.log('PASS concurrent production roots and roster rejection without a new competition profile')
  for (const s of [ordinary, event]) await listAndPlay(s)
  assert.equal(new Set(modes.flatMap(m => [m.sold, m.remaining])).size, 4)
  for (const s of [ordinary, event]) await trade(s, 1)
  console.log('PASS same UUIDs, distinct rank panels, action reports, offers, fees, payouts and item records')
  await stop(event)
  assert.equal(archives(source, modes[0], 'shutdown').length, 0)
  assert.equal(hash(archives(source, modes[0], 'auto')[0]), originalDaily)
  const frozen = snapshot(source, modes[1], true)
  await ordinary.seller.ask('report 1', modes[0].title)
  await stop(ordinary)
  assert.deepEqual(snapshot(source, modes[1], true), frozen)
  for (const m of modes) {
    checkAccounts(source, m, 1)
    m.frozen = snapshot(source, m, true)
    // RestoreDrill requires a new target. Create the ordinary root first, then its competition child.
    restore(source, m, 'auto', daily, m.initial)
    restore(source, m, 'shutdown', copy, snapshot(source, m))
    checkAccounts(copy, m, 1)
  }
  console.log('PASS both daily and shutdown archives restored byte for byte with the proper market generation')
  for (const m of modes) {
    const sibling = modes.find(o => m !== o)
    const untouched = snapshot(copy, sibling, true)
    const s = await start(copy, m)
    s.seller = await login(s, seller)
    s.buyer = await login(s, buyer)
    await checkBoard(s.seller, m)
    await s.buyer.ask('market buy ' + m.sold, '商品不存在')
    await trade(s, 2)
    await stop(s)
    checkAccounts(copy, m, 2)
    console.log(`PASS ${m.key} recovered seller=${read(account(copy, m, seller)).money} buyer=${read(account(copy, m, buyer)).money} item=${m.item} x4`)
    assert.deepEqual(snapshot(copy, sibling, true), untouched)
  }
  for (const m of modes) {
    const sibling = modes.find(o => m !== o)
    const untouched = snapshot(copy, sibling, true)
    const beforeDaily = archives(copy, m, 'auto')
    const dailyHash = hash(beforeDaily[0])
    const previous = archives(copy, m, 'shutdown')[0]
    const s = await start(copy, m)
    const returning = await login(s, seller)
    await checkBoard(returning, m)
    const customer = await login(s, buyer)
    await customer.ask('market buy ' + m.remaining, '商品不存在')
    await stop(s)
    assert.deepEqual(archives(copy, m, 'auto'), beforeDaily)
    assert.equal(hash(beforeDaily[0]), dailyHash)
    assert(!fs.existsSync(previous))
    assert.deepEqual(snapshot(copy, sibling, true), untouched)
    checkAccounts(copy, m, 2)
  }
  for (const m of modes) assert.deepEqual(snapshot(source, m, true), m.frozen)
  console.log('PASS restored hosts settle only their own orders once, rotate backups independently and leave sources intact')
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error)
  for (const s of servers) if (!s.closed) console.error(s.mode.key, s.log.slice(-1600))
}).finally(async () => {
  for (const s of servers) if (!s.closed) await stop(s).catch(error => { console.error(error); process.exitCode = 1 })
  if (work && [...servers].every(s => s.closed)) fs.rmSync(work, { recursive: true, force: true })
})
