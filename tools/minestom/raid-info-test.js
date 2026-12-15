// Run after :platform:minestom:installDist. Use --live or --narrow on 26444.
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
const mode = process.argv[2]
assert(process.argv.length <= 3 && [undefined, '--live', '--narrow'].includes(mode), 'Use raid-info-test.js [--live|--narrow]')
const port = mode ? 26444 : 26297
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
  bot.clears = 0
  bot._client.on('clear_dialog', () => { bot.clears++ })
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
  const previous = bot.dialogs.at(-1)?.exit_action?.action.command
  bot.chat(command)
  // A clock update can arrive before the response. Only navigation issues a new return token.
  const dialog = await wait(() => bot.dialogs.slice(index).find(d => !d.title.text.startsWith('新手指引') &&
    d.exit_action?.action.command !== previous), `${command} opens ${title}`)
  assert(dialog.title.text.includes(title), JSON.stringify(dialog.title))
  if (dialog.title.text.startsWith('撤离点')) body(dialog)
  return dialog
}

function button (dialog, label) {
  const click = dialog.actions?.find(a => a.label === label)?.action.command
  assert(click, `Missing ${label}: ${JSON.stringify(dialog.actions)}`)
  return click
}

const font = require('../../src/main/resources/ui/fontwidth.json')
const metrics = { maxRowWidth: 0, maxListHeight: 0, maxDetailHeight: 0 }
const textRows = page => {
  const block = Array.isArray(page.body) ? page.body[0] : page.body
  return (block.contents.text ?? block.contents).split('\n')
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
  if (page.title.text.startsWith('撤离点')) {
    const list = page.title.text.startsWith('撤离点情报')
    assert.equal(lines.length, 1)
    const rows = textRows(page)
    assert(rows.length <= (list ? 6 : 8), rows.join('\n'))
    for (const row of rows) {
      const width = [...row].reduce((sum, c) => sum + (font.widths[c] ?? font.default), 0)
      metrics.maxRowWidth = Math.max(metrics.maxRowWidth, width)
      assert(width <= lines[0].width - 8, `wrapped ${width}px: ${row}`)
    }
    const buttons = Math.ceil(page.actions.length / (page.columns ?? 2))
    assert(buttons <= (list ? 2 : 1))
    // Allow 4px on each text edge. Vanilla puts the return button in the 33px footer.
    const height = rows.length * 9 + 8 + 10 + buttons * 20 + (buttons - 1) * 2
    assert(height <= 180 - 2 * 33, `scroll required: ${height}px`)
    const key = list ? 'maxListHeight' : 'maxDetailHeight'
    metrics[key] = Math.max(metrics[key], height)
    button(page, list ? '刷新列表' : '刷新详情')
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
if sys.argv[2] == '--narrow':
    for key in ('proving', 'rustport', 'chiyuan'):
        raid = yaml.safe_load((src/'maps'/(key+'.yml')).read_text())
        raid.update(ai=[],bosses=[])
        template = raid['template']
        if not (out/'templates'/template).exists():
            shutil.copytree(src/'templates'/template, out/'templates'/template)
        (out/'maps'/(key+'.yml')).write_text(yaml.safe_dump(raid,allow_unicode=True))
    sys.exit(0)
raid = yaml.safe_load((src/'maps/proving.yml').read_text())
raid.update(id='info', ai=[], bosses=[], containers=[], spawns=[dict(group=1,x=99.5,y=65,z=35.5,yaw=180)])
raid['extracts'].append(dict(raid['extracts'][2],id='expensive',name='高价撤离点',cost=900000))
raid['extracts'].append(dict(raid['extracts'][0],id='unavailable',name='未开放点',chance=0))
(out/'maps/info.yml').write_text(yaml.safe_dump(raid,allow_unicode=True))
if sys.argv[2] == '--live':
    raid.update(id='live',containers=[dict(type='test_meds',x=99.5,y=65,z=33.5)])
    raid['extracts'][6].update(cost=5000,name='东侧收费站',x=105.5,z=35.5,radius=1.5,seconds=3)
    raid['extracts'].append(dict(raid['extracts'][1],id='short',name='短时窗口',opens=4,closes=9))
    (out/'maps/live.yml').write_text(yaml.safe_dump(raid,allow_unicode=True))
`, path.join(root, 'build/world-content'), mode ?? 'basic'], { cwd })
}

async function list (bot) {
  const home = await page(bot, '/cv', '行动终端')
  return page(bot, button(home, '撤离点情报'), '撤离点情报')
}

function sameControls (actual, original) {
  assert.deepEqual(actual.title, original.title)
  assert.deepEqual(actual.exit_action, original.exit_action)
  assert.deepEqual(actual.actions, original.actions)
  assert.equal(actual.columns, original.columns)
  assert.equal(textRows(actual).length, textRows(original).length, 'live update moved the controls')
}

async function update (bot, original, check, what) {
  return wait(() => {
    const current = bot.dialogs.at(-1)
    sameControls(current, original)
    return check(body(current)) && current
  }, what, 12000)
}

function turn (bot, current, number) {
  const [, from, total] = current.title.text.match(/(\d+)\/(\d+)$/)
  assert.equal(Math.abs(number - Number(from)), 1)
  return page(bot, button(current, number > Number(from) ? '下一页' : '上一页'), `${number}/${total}`)
}

// Exercise every original point and every return button with the exported map geometry.
async function narrowPages () {
  const maps = [['proving', 'NORMAL', 6], ['rustport', 'NORMAL', 6], ['chiyuan', 'CONFIDENTIAL', 7]]
  for (const [map] of maps) require('./eligible')(cwd, prefix + map[0])
  await start()
  for (const [map, tier, count] of maps) {
    const bot = await login(map[0])
    await bot.ask(`queue ${map} ${tier}`, `· ${map} · 小队`)
    const pages = Math.ceil(count / 3)
    let current = await list(bot)
    for (let n = 1; n <= count; ++n) {
      const number = Math.ceil(n / 3)
      if (n > 1 && n % 3 === 1) current = await turn(bot, current, number)
      assert(current.title.text.endsWith(`${number}/${pages}`))
      const entry = current.actions.find(a => a.label.startsWith(n + '. '))
      assert(entry, `${map} missing exit ${n}`)
      const detail = await page(bot, entry.action.command, `撤离点详情 · ${n}`)
      assert(body(detail).includes(entry.label.split('. ')[1]))
      current = await page(bot, detail.exit_action.action.command, `${number}/${pages}`)
    }
    const fresh = await page(bot, button(current, '刷新列表'), `${pages}/${pages}`)
    assert.notEqual(button(current, '刷新列表'), button(fresh, '刷新列表'))
    await page(bot, fresh.exit_action.action.command, '行动终端')
    await bot.ask('leave confirm', '已放弃')
    console.log('PASS narrow list and detail navigation', map, pages, count)
  }
  console.log('PASS 320x180 and 320x240 projected bounds', metrics)
  await stop()
}

async function livePages () {
  fs.mkdirSync(path.dirname(file('P')), { recursive: true })
  for (const suffix of ['P', 'Q', 'R']) {
    const name = prefix + suffix
    const record = { name, uuid: nameToMcOfflineUUID(name), money: suffix === 'P' ? 4900 : 10000, level: 8,
      receivedStarter: true, briefed: true, tutorialDone: true,
      // The child runs in UTC. Keep this withdrawal free of task and level payouts.
      xp: 0, taskDay: Math.floor((Date.now() - 4 * 3600000) / 86400000),
      tasks: ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 20 })),
      loadout: suffix === 'Q' ? { 36: { id: 'pack_1', amount: 1 } } : {},
      stash: suffix === 'P' ? [{ id: 'screws', amount: 2 }] : [] }
    fs.writeFileSync(file(suffix), JSON.stringify(record), { flag: 'wx' })
  }
  await start(5)
  const [a, b, buyer] = await Promise.all(['P', 'Q', 'R'].map(login))
  await a.ask('market list 1 500', '已上架')
  const market = JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/market.json'), 'utf8'))
  const order = Object.keys(market.listings)[0]
  assert(order)
  await a.ask('party invite ' + b.username, '已发出邀请')
  await b.ask('party accept', '已加入小队')
  await a.ask('queue live NORMAL', '· live · 小队')
  await b.expect('· live · 小队')
  const before = a.profile()
  assert(before.activeRaid && before.activeRaid === b.profile().activeRaid)
  assert.equal(before.money, 4890)
  const [first, teammate] = await Promise.all([list(a), list(b)])
  assert(first.title.text.endsWith('1/3'))
  assert(body(first).includes('余额不足') && !body(teammate).includes('余额不足'))
  const [middle, other] = await Promise.all([turn(a, first, 2), turn(b, teammate, 2)])
  assert(body(middle).includes('5. 禁背包撤离点') && !body(middle).includes('无法携带背包'))
  assert(body(other).includes('此撤离点无法携带背包通过'))
  const lastPage = await turn(a, middle, 3)
  assert(body(lastPage).includes('秒后开放'))
  const clears = a.clears
  const sequence = a.dialogs.length
  await update(a, lastPage, s => s.includes('9. 短时窗口') && !s.includes('秒后开放') && s.includes('秒后关闭'), 'opens on third page')
  await update(a, lastPage, s => s.includes('已关闭'), 'closes on third page')
  assert.equal(a.clears, clears)
  let previous = lastPage
  for (const next of a.dialogs.slice(sequence)) {
    sameControls(next, lastPage)
    assert.notEqual(body(next), body(previous), 'duplicate refresh')
    previous = next
  }
  assert.deepEqual(a.profile(), before)
  const paid = await page(a, button(lastPage, '7. 东侧收费站'), '撤离点详情 · 7')
  assert(body(paid).includes('余额不足') && body(paid).includes('当前余额 ◈' + before.money))
  await buyer.ask('market buy ' + order, '已存入仓库')
  const credited = before.money + 475
  assert.equal(credited, 5365)
  await update(a, paid, s => s.includes('当前余额 ◈' + credited) && s.includes('当前状态 · 可用'), 'sale changes eligibility')
  assert.equal(a.profile().money, credited)
  sameControls(b.dialogs.at(-1), other)
  assert(body(b.dialogs.at(-1)).includes('余额 ◈10000'))
  assert(body(b.dialogs.at(-1)).includes('无法携带背包'))
  const returned = await page(a, paid.exit_action.action.command, '3/3')
  assert(!body(returned).includes('余额不足'))
  console.log('PASS third page opening and closing, live sale and personal fee/backpack eligibility', before.money, credited)

  const main = await turn(a, returned, 2)
  const heading = s => s.match(/([↑↗→↘↓↙←↖]) 7 米 · 东/)?.[1]
  const original = heading(body(main))
  assert(original)
  await a.look(a.entity.yaw + Math.PI, 0, true)
  await update(a, main, s => heading(s) && heading(s) !== original, 'list turns with viewer')
  const detail = await page(a, button(main, '4. 电闸撤离点'), '撤离点详情 · 4')
  await a.look(-Math.PI / 2, 0, true)
  a.setControlState('forward', true)
  try { await wait(() => a.entity.position.x > 101.3, 'walk east') } finally { a.clearControlStates() }
  await update(a, detail, s => /↑ [45] 米 · 东/.test(s), 'detail changes distance and bearing')
  const leverPos = b.entity.position.floored().offset(-2, 1, 0)
  const lever = await wait(() => b.blockAt(leverPos)?.name === 'lever' && b.blockAt(leverPos), 'lever')
  await b.activateBlock(lever)
  await b.expect('已拉下')
  await update(a, detail, s => s.includes('秒后统一发车'), 'shared lever detail')
  await update(b, other, s => s.includes('秒后统一发车'), 'shared lever list')
  await update(a, detail, s => s.includes('需要先开启试验场电闸'), 'departure expired')
  const refresh = button(detail, '刷新详情')
  const fresh = await page(a, refresh, '撤离点详情 · 4')
  assert.notEqual(refresh, button(fresh, '刷新详情'))
  a.chat(refresh)
  a.chat(detail.exit_action.action.command)
  b.chat(button(fresh, '刷新详情'))
  await sleep(1100)
  sameControls(a.dialogs.at(-1), fresh)
  sameControls(b.dialogs.at(-1), other)
  console.log('PASS live heading, distance, shared lever, manual refresh and old or foreign tokens')

  const hit = await wait(() => Object.values(b.entities).find(e => e.name === 'interaction' &&
    Math.hypot(e.position.x - 99.5, e.position.z - 33.5) < 0.1), 'search target')
  await b.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  const chest = await wait(() => b.currentWindow?.slots[0] && b.currentWindow, 'search opens')
  assert(JSON.stringify(chest.title).includes('测试军械库'))
  const marker = b.dialogs.length
  const closed = b.clears
  b.chat(button(other, '刷新列表'))
  await sleep(350)
  assert.equal(b.currentWindow, chest)
  assert.equal(b.clears, closed)
  b.closeWindow(chest)
  b.chat(button(other, '4. 电闸撤离点'))
  b.chat(other.exit_action.action.command)
  await sleep(1200)
  assert.equal(b.dialogs.length, marker)
  const active = await list(b)
  const terminal = await page(b, active.exit_action.action.command, '行动终端')
  b.chat(button(active, '下一页'))
  await sleep(1200)
  assert.equal(b.dialogs.at(-1), terminal)
  const exit = await page(a, '/cv leave', '放弃行动？')
  a.chat(button(fresh, '刷新详情'))
  await sleep(1200)
  assert.equal(a.dialogs.at(-1), exit)
  await page(a, exit.exit_action.action.command, '行动终端')
  assert.equal(a.profile().money, credited)
  assert.equal(a.profile().activeRaid, before.activeRaid)
  console.log('PASS direct crate open and close, return and surrender warning own the screen')

  const old = await list(a)
  a.quit()
  await wait(() => !clients.has(a), 'disconnect')
  await sleep(300)
  const back = await login('P')
  await back.expect('· live · 小队')
  assert.equal(back.profile().activeRaid, before.activeRaid)
  const newList = await list(back)
  back.chat(button(old, '下一页'))
  await sleep(1200)
  sameControls(back.dialogs.at(-1), newList)
  const last = await turn(back, await turn(back, newList, 2), 3)
  const hold = await page(back, button(last, '7. 东侧收费站'), '撤离点详情 · 7')
  assert(body(hold).includes('尚未进圈') && body(hold).includes('当前状态 · 可用'))
  await back.look(-Math.PI / 2, 0, true)
  back.setControlState('forward', true)
  try { await wait(() => back.entity.position.x >= 105, 'walk into paid exit') } finally { back.clearControlStates() }
  await update(back, hold, s => s.includes('已在圈内'), 'visible hold')
  assert.equal(back.profile().money, credited)
  await back.expect('已支付 ◈5000')
  const receipt = await wait(() => back.dialogs.find(d => d.title.text === '行动结算'), 'settled without closing details')
  const paidOut = back.profile()
  assert(!paidOut.activeRaid)
  assert.equal(paidOut.stats.extracts, 1)
  assert.equal(paidOut.reports.length, 1)
  assert(paidOut.reports[0].outcome.includes('东侧收费站'))
  assert.equal(paidOut.level, before.level)
  assert.equal(paidOut.reports[0].levelReward ?? 0, 0)
  assert.deepEqual(paidOut.tasks, before.tasks)
  assert.equal(paidOut.stats.market_income, 475)
  assert.equal(paidOut.money, credited - 5000, 'paid exit debited exactly once')
  back.chat(button(hold, '刷新详情'))
  await sleep(1100)
  assert.equal(back.dialogs.at(-1), receipt)
  await back.ask('status', '大厅')
  const end = back.dialogs.length
  back.chat(button(newList, '刷新列表'))
  await sleep(1100)
  assert.equal(back.dialogs.length, end)
  assert.deepEqual(back.profile(), paidOut, 'late commands changed the settled profile')
  await b.ask('leave confirm', '已放弃')
  console.log('PASS reconnect replaces controls, paid extraction through live detail, no reopening over receipt or lobby')
  await stop()
  assert.equal(back.profile().money, 365, 'durable balance after shutdown')
  console.log('PASS paid exit profile before, after and on disk', credited, paidOut.money, back.profile().money)
}

async function run () {
  fixtures()
  if (mode === '--live') return livePages()
  if (mode === '--narrow') return narrowPages()
  await start()
  const a = await login('A'), b = await login('B')
  await a.ask('queue info NORMAL', '· info · 小队')
  await b.ask('queue info NORMAL', '· info · 小队')
  const original = a.profile()
  assert(original.activeRaid && b.profile().activeRaid && original.activeRaid !== b.profile().activeRaid)
  const [first, other] = await Promise.all([list(a), list(b)])
  const rows = body(first)
  for (const text of ['常驻撤离点', '秒后开放', '费用 ◈5000']) assert(rows.includes(text), rows)
  const link = button(first, '3. 付费撤离点')
  const paid = await page(a, link, '撤离点详情')
  for (const text of ['当前状态 · 可用', '费用 ◈5000', '当前余额 ◈150000', '尚未进圈', '(106 65 26)', '停留 6 秒']) {
    assert(body(paid).includes(text), body(paid))
  }
  a.chat(link)
  b.chat(link)
  await sleep(200)
  sameControls(a.dialogs.at(-1), paid)
  sameControls(b.dialogs.at(-1), other)
  const updated = await page(a, button(paid, '刷新详情'), '撤离点详情')
  const back = await page(a, updated.exit_action.action.command, '撤离点情报')
  const middle = await turn(a, back, 2)
  const restrictions = body(middle)
  for (const text of ['需要先开启试验场电闸', '此撤离点无法携带背包通过', '剩余名额 2/2 人', '7 米 · 东']) {
    assert(restrictions.includes(text), restrictions)
  }
  const last = await turn(a, middle, 3)
  assert(body(last).includes('余额不足') && body(last).includes('本局未开放'))
  const costly = await page(a, button(last, '7. 高价撤离点'), '撤离点详情')
  assert(body(costly).includes('余额不足') && body(costly).includes('费用 ◈900000'))
  const same = await page(a, costly.exit_action.action.command, '3/3')
  const previous = await turn(a, await turn(a, same, 2), 1)
  await page(a, previous.exit_action.action.command, '行动终端')
  assert.deepEqual(a.profile(), original)
  const index = a.dialogs.length
  await a.ask('exits', '撤离点情报 · 余额 ◈150000')
  await a.ask('extracts', '需要先开启试验场电闸')
  assert.equal(a.dialogs.length, index)
  console.log('PASS all three list pages, live personal restrictions, old and foreign tokens, no profile writes and both chat aliases')

  const position = a.entity.position.floored().offset(-2, 1, 0)
  const lever = await wait(() => a.blockAt(position)?.name === 'lever' && a.blockAt(position), 'real switch')
  const otherSwitch = await page(b, button(await turn(b, other, 2), '4. 电闸撤离点'), '撤离点详情')
  const waiting = await page(a, button(await turn(a, await list(a), 2), '4. 电闸撤离点'), '撤离点详情')
  assert(body(waiting).includes('试验场电闸 (97 66 35)') && body(waiting).includes('拉闸后 8 秒'))
  assert(!a.blockAt(position).getProperties().powered)
  await a.ask('status', '常驻撤离点')
  await a.activateBlock(lever)
  await a.expect('已拉下')
  const started = await page(a, button(await turn(a, await list(a), 2), '4. 电闸撤离点'), '撤离点详情')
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
  const overview = await turn(late, await list(late), 2)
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
  console.error(error, [...clients].map(bot => [bot.lines.slice(-7), bot.entity?.position, bot.dialogs.at(-1)?.body]), server?.log)
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
