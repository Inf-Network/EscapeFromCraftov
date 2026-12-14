// Run after :platform:minestom:installDist. Only the private child on 26295 is used.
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
const port = 26295
const prefix = 'rp' + randomBytes(4).toString('hex')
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

async function start () {
  assert.deepEqual(listener(), [])
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '5',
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

async function stop (failedId) {
  server.stopping = true
  for (const bot of clients) bot.quit()
  await wait(() => !clients.size, 'logout')
  server.child.stdin.write('stop\n')
  await wait(() => server.closed, 'shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
  const errors = server.log.split('\n').filter(line => line.includes(' ERROR ')).map(line => line.split(' - ').at(-1))
  assert.deepEqual(errors, failedId ? [`Profile failed for ${failedId}`, `Settlement failed for ${failedId}`,
    'Could not complete profile flush or shutdown backup'] : [])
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
  bot.dialogs = []
  bot._client.on('show_dialog', packet => bot.dialogs.push(nbt.simplify(packet.dialog.data)))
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

async function page (bot, command, title) {
  const index = bot.dialogs.length
  bot.chat(command)
  await wait(() => bot.dialogs.length > index && !bot.dialogs.at(-1).title.text.startsWith('新手指引'), `${command} opens ${title}`)
  const dialog = bot.dialogs.at(-1)
  assert(dialog.title.text.includes(title), JSON.stringify(dialog.title))
  return dialog
}

function button (dialog, label) {
  const click = dialog.actions?.find(a => a.label === label)?.action.command
  assert(click, `Missing ${label}: ${JSON.stringify(dialog.actions)}`)
  return click
}

function seed (suffix, name, rankPoints, extracted, reports = []) {
  const record = { name, uuid: nameToMcOfflineUUID(prefix + suffix), money: 75000, level: 6, rankPoints,
    receivedStarter: true, briefed: true, tutorialDone: true, reports, loadout: { 3: { id: 'gold_bar', amount: 1 } },
    stats: { raids: 30, extracts: 18, deaths: 12, kills: 7, ai_kills: 45, extracted_value: extracted } }
  fs.writeFileSync(file(suffix), JSON.stringify(record), { flag: 'wx' })
}

function body (page) {
  const lines = Array.isArray(page.body) ? page.body : [page.body]
  for (const line of lines) assert(line.width <= 300, JSON.stringify(line))
  if (page.actions) {
    // The vanilla codec omits default values (two columns, 150px buttons).
    const columns = page.columns ?? 2
    const width = Math.max(...page.actions.map(a => a.width ?? 150))
    assert(columns * width + (columns - 1) * 10 <= 300, JSON.stringify(page.actions))
  }
  return JSON.stringify(lines)
}

async function standings (bot) {
  const terminal = await page(bot, '/cv', '战术终端')
  let overview = await page(bot, button(terminal, '排位战绩'), '排位战绩')
  for (let i = 0; i < 10 && body(overview).includes('正在读取'); ++i) {
    await sleep(200)
    overview = await page(bot, button(overview, '刷新榜单'), '排位战绩')
  }
  assert(!body(overview).includes('正在读取'))
  return overview
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  fs.accessSync(launcher, fs.constants.X_OK)
  fs.accessSync(path.join(root, 'build/world-content/maps/proving.yml'))
  cwd = fs.mkdtempSync(path.join(root, 'build/rank-panel-'))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  const reports = Array.from({ length: 20 }, (_, i) => ({ time: 1767225600000 - i * 86400000,
    map: `私人地图${i + 1}`, tier: '常规 · 排位', outcome: i === 1 ? '阵亡' : '撤离成功',
    seconds: 95, kills: 1, aiKills: 2, xp: 167, rankDelta: i === 1 ? -12 : 8,
    ...(i === 0 ? { profit: -2500, levelReward: 20000 } : i === 1 ? { lostValue: 900 } : { extractedValue: 3000 }) }))
  seed('a', 'OldName', 1720, 123456, reports)
  seed('b', 'BeforeLogin', 1900, 321)
  for (let i = 1; i <= 10; i++) seed('x' + i, 'Offline' + i, 1800 - i, i * 100000000)
  const offline = fs.readFileSync(file('x10'))
  await start()
  let a = await login('a')
  const b = await login('b')
  const board = await standings(a)
  const summary = body(board)
  assert(summary.includes('出击 30 · 撤离 18 · 阵亡 12'))
  assert(summary.includes('击败干员 7 · 击败守卫 45'))
  assert(summary.includes('累计带出 ◈123,456'))
  assert(summary.includes(`1. ${b.username} · 传奇 · 1900`))
  assert(!summary.includes('BeforeLogin'))
  assert(summary.includes('8. Offline7 · 大师') && !summary.includes('9. Offline8'))
  assert(summary.includes('1. Offline10 · ◈10亿') && summary.includes('8. Offline3 · ◈3亿'))
  assert(summary.includes('私人地图5') && !summary.includes('私人地图6'))
  assert.deepEqual(fs.readFileSync(file('x10')), offline)
  console.log('PASS personal totals, two top eights including offline players and five recent results')
  const link = button(board, '个人战报')
  const other = await standings(b)
  assert(!body(other).includes('私人地图'))
  b.chat(link)
  await sleep(180)
  assert.equal(b.dialogs.at(-1), other)
  const empty = await page(b, button(other, '个人战报'), '个人战报')
  assert(body(empty).includes('还没有行动记录'))
  const list = await page(a, link, '个人战报')
  a.chat(link)
  await sleep(180)
  assert.equal(a.dialogs.at(-1), list)
  const first = await page(a, button(list, '战报 #1'), '战报 #1')
  assert(body(first).includes('净收益 ◈-2,500') && body(first).includes('升级奖励 ◈20,000'))
  const second = await page(a, button(first, '较早一场'), '战报 #2')
  assert(body(second).includes('损失 ◈900') && body(second).includes('排位分 -12'))
  let history = await page(a, second.exit_action.action.command, '个人战报')
  assert.equal(history.title.text, '个人战报 · 1/7')
  const saved = a.profile()
  const stale = button(history, '下一页')
  for (let i = 2; i <= 7; i++) {
    history = await page(a, button(history, '下一页'), `${i}/7`)
    assert(history.actions.length <= 6)
    assert(body(history).includes(`私人地图${i * 3 - 2}`))
    if (i === 2) {
      a.chat(stale)
      await sleep(180)
      assert.equal(a.dialogs.at(-1), history)
      const newer = await page(a, button(history, '上一页'), '1/7')
      const third = await page(a, button(newer, '战报 #3'), '战报 #3')
      const fourth = await page(a, button(third, '较早一场'), '战报 #4')
      history = await page(a, fourth.exit_action.action.command, '2/7')
      assert(body(history).includes('私人地图4'))
    }
  }
  const last = await page(a, button(history, '战报 #20'), '战报 #20')
  assert(body(last).includes('带出 ◈3,000'))
  const back = await page(a, last.exit_action.action.command, '7/7')
  assert.deepEqual(a.profile(), saved)
  const home = await page(a, back.exit_action.action.command, '战术终端')
  await page(a, button(home, '个人战报'), '个人战报')
  await a.ask('rank', '排位分 1720')
  await a.ask('report 1', '净收益 ◈-2500')
  await a.ask('report 20', '战报 #20')
  await a.ask('report 21', '用法')
  console.log('PASS 320px dialog bounds, private tokens, all pages, both terminal entries and chat commands')
  await b.ask('queue proving NORMAL ranked', '行动 #')
  b.quit()
  await wait(() => !clients.has(b) && !b.profile().activeRaid && b.profile().reports.length, 'offline settlement', 25000)
  const points = b.profile().rankPoints
  assert(points < 1900)
  await sleep(200)
  const updated = body(await standings(a))
  assert(updated.includes(`1. ${b.username} · 传奇 · ${points}`), updated)
  assert(!updated.includes('传奇 · 1900'))
  await stop()
  await start()
  a = await login('a')
  assert(body(await standings(a)).includes(`1. ${b.username} · 传奇 · ${points}`))
  assert.deepEqual(fs.readFileSync(file('x10')), offline)
  const retry = await login('b')
  await retry.ask('queue proving NORMAL ranked', '行动 #')
  const journal = file('b') + '.unsaved'
  fs.writeFileSync(journal, 'fixture', { flag: 'wx' })
  retry.chat('/cv leave confirm')
  await wait(() => !clients.has(retry), 'failed settlement disconnect')
  assert.match(retry.failure?.message, /档案读写失败/)
  assert(body(await standings(a)).includes(`1. ${b.username} · 传奇 · ${points}`))
  assert.equal(retry.profile().rankPoints, points)
  assert(server.log.includes('pending profile journal: ./minestom-data/players/' + retry._client.uuid + '.json'))
  await stop(retry._client.uuid)
  console.log('PASS offline settlement and restart, failed write keeps prior standings, loopback shutdown')
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => bot.lines.slice(-7)), server?.log)
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
