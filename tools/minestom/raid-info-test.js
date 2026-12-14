// Run after :platform:minestom:installDist. Only the private child on 26297 is used.
const assert = require('node:assert/strict')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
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
const port = 26297
const prefix = 'info' + randomBytes(4).toString('hex')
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

async function start (switchSeconds = 8) {
  assert.deepEqual(listener(), [])
  assert(!server || server.closed)
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '1', CRAFTOV_SWITCH_SECONDS: String(switchSeconds), CRAFTOV_RECONNECT_SECONDS: '5',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: path.join(cwd, 'content')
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
  assert.doesNotMatch(server.log, /\bERROR\b/)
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

function fixtures () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/raid-info-'))
  // The original switch is within reach. All exits are outside the landing area.
  execFileSync('python3', ['-c', `
from pathlib import Path
import sys, yaml, shutil
src = Path(sys.argv[1])
out = Path('content')
(out / 'maps').mkdir(parents=True)
for name in ('craftov_tpl_proving', 'craftov_lobby'):
    shutil.copytree(src/'templates'/name, out/'templates'/name)
raid = yaml.safe_load((src/'maps/proving.yml').read_text())
raid.update(id='info', ai=[], bosses=[], containers=[], spawns=[dict(group=1,x=99.5,y=65,z=35.5,yaw=180)])
raid['extracts'].append(dict(raid['extracts'][2],id='expensive',name='高价撤离点',cost=900000))
raid['extracts'].append(dict(raid['extracts'][0],id='unavailable',name='未开放点',chance=0))
(out/'maps/info.yml').write_text(yaml.safe_dump(raid,allow_unicode=True))
`, path.join(root, 'build/world-content')], { cwd })
}

async function list (bot) {
  const home = await page(bot, '/cv', '行动终端')
  return page(bot, button(home, '撤离点情报'), '撤离点情报')
}

async function run () {
  fixtures()
  await start()
  const a = await login('A'), b = await login('B')
  await a.ask('queue info NORMAL', '· info · 小队')
  await b.ask('queue info NORMAL', '· info · 小队')
  const original = a.profile()
  assert(original.activeRaid && b.profile().activeRaid && original.activeRaid !== b.profile().activeRaid)
  const [first, other] = await Promise.all([list(a), list(b)])
  const rows = body(first)
  for (const text of ['常驻撤离点', '秒后开放', '费用 ◈5000', '需要先开启试验场电闸',
    '此撤离点无法携带背包通过', '剩余名额 2/2 人', '7 米 · 东']) assert(rows.includes(text), rows)
  const link = button(first, '3. 付费撤离点')
  const paid = await page(a, link, '撤离点详情')
  for (const text of ['当前状态 · 可用', '费用 ◈5000', '当前余额 ◈150000', '尚未进圈', '(106 65 26)', '停留 6 秒']) {
    assert(body(paid).includes(text), body(paid))
  }
  a.chat(link)
  b.chat(link)
  await sleep(200)
  assert.equal(a.dialogs.at(-1), paid)
  assert.equal(b.dialogs.at(-1), other)
  const updated = await page(a, button(paid, '刷新详情'), '撤离点详情')
  const back = await page(a, updated.exit_action.action.command, '撤离点情报')
  const last = await page(a, button(back, '下一页'), '2/2')
  assert(body(last).includes('余额不足') && body(last).includes('本局未开放'))
  const costly = await page(a, button(last, '7. 高价撤离点'), '撤离点详情')
  assert(body(costly).includes('余额不足') && body(costly).includes('费用 ◈900000'))
  const same = await page(a, costly.exit_action.action.command, '2/2')
  const previous = await page(a, button(same, '上一页'), '1/2')
  await page(a, previous.exit_action.action.command, '行动终端')
  assert.deepEqual(a.profile(), original)
  const index = a.dialogs.length
  await a.ask('exits', '撤离点情报 · 余额 ◈150000')
  await a.ask('extracts', '需要先开启试验场电闸')
  assert.equal(a.dialogs.length, index)
  console.log('PASS both list pages, live personal restrictions, old and foreign tokens, no profile writes and both chat aliases')

  const position = a.entity.position.floored().offset(-2, 1, 0)
  const lever = await wait(() => a.blockAt(position)?.name === 'lever' && a.blockAt(position), 'real switch')
  const otherSwitch = await page(b, button(other, '4. 电闸撤离点'), '撤离点详情')
  const waiting = await page(a, button(await list(a), '4. 电闸撤离点'), '撤离点详情')
  assert(body(waiting).includes('试验场电闸 (97 66 35)') && body(waiting).includes('拉闸后 8 秒'))
  assert(!a.blockAt(position).getProperties().powered)
  await a.ask('status', '常驻撤离点')
  await a.activateBlock(lever)
  await a.expect('已拉下')
  const started = await page(a, button(await list(a), '4. 电闸撤离点'), '撤离点详情')
  const remaining = dialog => Number(body(dialog).match(/(\d+) 秒后统一发车/)?.[1])
  assert(body(started).includes('电闸已开启') && remaining(started) > 0)
  await sleep(1300)
  const refreshed = await page(a, button(started, '刷新详情'), '撤离点详情')
  assert(remaining(refreshed) < remaining(started))
  const isolated = await page(b, button(otherSwitch, '刷新详情'), '撤离点详情')
  assert(body(isolated).includes('需要先开启试验场电闸'))
  assert(!b.blockAt(position).getProperties().powered)
  assert.equal(a.lines.filter(line => line.includes('已拉下')).length, 1)
  const stale = button(refreshed, '刷新详情')
  await wait(() => !a.blockAt(position).getProperties().powered, 'departure without a rider')
  const ended = await page(a, stale, '撤离点详情')
  assert(body(ended).includes('需要先开启试验场电闸'))
  assert.deepEqual(a.profile(), original)
  const old = button(ended, '刷新详情')
  await a.ask('leave confirm', '已放弃本次行动')
  await a.ask('status', '大厅')
  const count = a.dialogs.length
  a.chat(old)
  await sleep(180)
  assert.equal(a.dialogs.length, count)
  await b.ask('leave confirm', '已放弃本次行动')
  console.log('PASS read-only real switch detail, decreasing shared clock, isolated instances, expiry and stale lobby action')
  await stop()

  // The proving map lasts 30 minutes. Keep the actual departure active beyond its deadline.
  await start(1900)
  const late = await login('C')
  await late.ask('queue info NORMAL', '· info · 小队')
  const switchBlock = await wait(() => late.blockAt(position)?.name === 'lever' && late.blockAt(position), 'late switch')
  await late.activateBlock(switchBlock)
  await late.expect('已拉下')
  const overview = await list(late)
  assert(body(overview).includes('发车前行动将结束'))
  const detail = body(await page(late, button(overview, '4. 电闸撤离点'), '撤离点详情'))
  assert(detail.includes('当前状态 · 发车前行动将结束'))
  assert(!detail.includes('当前状态 · 可用') && !detail.includes('秒后统一发车'))
  await late.ask('exits', '秒后出发')
  assert(late.blockAt(position).getProperties().powered)
  await late.ask('leave confirm', '已放弃本次行动')
  await stop()
  console.log('PASS late departure warning on both pages with shared clock and exits chat intact')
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
