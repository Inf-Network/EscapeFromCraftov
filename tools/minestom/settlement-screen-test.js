// Run after :platform:minestom:installDist. Only the private child on 26298 is used.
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
const port = 26298
const prefix = 'ss' + randomBytes(4).toString('hex')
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
    ...require('./spawn-fixture'), CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '5',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: 'content'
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

function prepare () {
  cwd = fs.mkdtempSync(path.join(root, 'build/settlement-screen-'))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  const fixture = spawnSync('python3', ['-B', '-c', `
import shutil, sys, yaml
from pathlib import Path
base = Path(sys.argv[1]); out = Path('content'); (out / 'maps').mkdir(parents=True)
data = yaml.safe_load((base / 'maps/proving.yml').read_text())
for template in ['craftov_lobby', data['template']]:
    shutil.copytree(base/'templates'/template, out/'templates'/template)
data.update(spawns=[dict(group=1,x=13.5,y=65,z=95.5,yaw=180),dict(group=2,x=13.5,y=65,z=93.0,yaw=0)],ai=[],bosses=[])
data['extracts'][0].update(x=8.5,z=95.5,radius=2.0,seconds=2)
(out/'maps/proving.yml').write_text(yaml.safe_dump(data,allow_unicode=True))
`, path.join(root, 'build/world-content')], { cwd, encoding: 'utf8' })
  assert.equal(fixture.status, 0, fixture.stderr)
  for (const suffix of ['a', 'b', 'fail', 'void', 'lost']) {
    const name = prefix + suffix
    const record = { name, uuid: nameToMcOfflineUUID(name), money: 75000, level: 6, rankPoints: 1000,
      receivedStarter: true, briefed: true, tutorialDone: suffix !== 'a', tutorialMask: suffix === 'a' ? 39 : 0,
      taskDay: Math.floor((Date.now() - 14400000) / 86400000),
      tasks: ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 10 })),
      loadout: { 3: { id: 'gold_bar', amount: 1 } }, secure: [{ id: 'screws', amount: 2 }] }
    fs.writeFileSync(file(suffix), JSON.stringify(record), { flag: 'wx' })
  }
}

const results = bot => bot.dialogs.filter(d => d.title.text === '行动结算')
async function result (bot, count = 1) {
  await wait(() => results(bot).length >= count, `${bot.username} settlement dialog`)
  assert.equal(results(bot).length, count)
  return results(bot).at(-1)
}

async function relog (bot, suffix) {
  bot.quit()
  await wait(() => !clients.has(bot), 'disconnect')
  await sleep(350)
  return login(suffix)
}

async function extractAndNavigate () {
  let a = await login('a')
  const b = await login('b')
  await a.ask('queue proving NORMAL ranked', '行动 #')
  const key = a.profile().activeRaid
  const firstWarning = await page(a, '/cv leave', '放弃行动？')
  assert(JSON.stringify(firstWarning.body).includes('安全箱'))
  const firstToken = button(firstWarning, '确认放弃')
  await page(a, firstWarning.exit_action.action.command, '行动终端')
  a.chat(firstToken)
  await a.ask('status', '行动 #')
  assert.equal(a.profile().activeRaid, key)
  const previousConnection = button(await page(a, '/cv leave', '放弃行动？'), '确认放弃')
  a = await relog(a, 'a')
  await a.expect('行动 #')
  a.chat(previousConnection)
  await a.ask('status', '行动 #')
  assert.equal(a.profile().activeRaid, key)
  assert.equal(results(a).length, 0)
  console.log('PASS /cv leave does not abandon a raid on cancel or a stale connection')
  assert.equal(results(a).length, 0)
  await sleep(400)
  await a.look(Math.PI / 2, 0, true)
  a.setControlState('forward', true)
  try { await wait(() => Math.abs(a.entity.position.x - 8.5) < 0.9, 'walk to exit') } finally { a.clearControlStates() }
  const win = await result(a)
  const text = body(win)
  for (const value of ['撤离成功', '常驻撤离点', '试验场', '排位分', '金条', '螺丝钉盒', '净收益 +◈0', '带入价值 ◈68,600', '带出价值 ◈68,600']) {
    assert(text.includes(value), `${value}: ${text}`)
  }
  assert.equal(a.profile().reports.length, 1)
  assert.equal(a.profile().reports[0].profit, 0)
  assert(a.profile().tutorialDone)
  assert(!a.profile().activeRaid)
  assert.equal(results(b).length, 0)
  const before = a.profile()
  const old = button(win, '再来一局')
  const other = await page(b, '/cv', '战术终端')
  b.chat(old)
  const history = await page(a, button(win, '个人战报'), '个人战报')
  a.chat(old)
  await sleep(250)
  assert.equal(b.dialogs.at(-1), other)
  assert.equal(a.dialogs.at(-1), history)
  assert(body(history).includes('常驻撤离点'))
  assert.deepEqual(a.profile(), before)
  console.log('PASS rejoin before extraction, compact receipt, guide completion, owner-only actions and history')

  await a.ask('queue proving NORMAL', '行动 #')
  a.chat('/cv leave confirm')
  a.chat('/cv leave confirm')
  const loss = await result(a, 2)
  assert(body(loss).includes('遗失物资') && body(loss).includes('安全箱带出 ◈600'))
  assert(body(loss).includes('损失 ◈68,000') && body(loss).includes('金条'))
  assert(!body(loss).includes('螺丝钉盒'))
  const again = button(loss, '再来一局')
  const deploy = await page(a, again, '部署行动')
  a.chat(again)
  await sleep(300)
  assert.equal(a.dialogs.at(-1), deploy)
  assert.equal(a.profile().reports.length, 2)
  assert.equal(a.profile().stats.deaths, 1)
  assert.equal(results(a).length, 2)
  const back = await relog(a, 'a')
  const guide = await page(back, '/cv', '战术终端')
  back.chat(again)
  await sleep(200)
  assert.equal(back.dialogs.at(-1), guide)
  assert.equal(results(back).length, 0)
  assert.equal(back.profile().reports.length, 2)
  await b.ask('queue proving NORMAL', '行动 #')
  const active = b.profile().activeRaid
  await b.ask('leave confirm typo', '输入 /cv leave')
  const warning = await page(b, '/cv leave', '放弃行动？')
  const command = button(warning, '确认放弃')
  back.chat(command)
  await back.ask('status', '大厅')
  assert.equal(b.profile().activeRaid, active)
  assert.equal(results(b).length, 0)
  b.chat(command)
  b.chat(command)
  const settled = await result(b)
  const committed = b.profile()
  const openItems = button(settled, '物资明细')
  const items = await page(b, openItems, '物资明细 · 1/1')
  assert(body(items).includes('金条 ×1') && body(items).includes('◈68,000'))
  b.chat(openItems)
  await sleep(200)
  assert.equal(b.dialogs.at(-1), items)
  const returnToken = (items.exit_action ?? items.action).action.command
  const returned = await page(b, returnToken, '行动结算')
  assert.equal(body(returned), body(settled))
  b.chat(returnToken)
  b.chat(button(settled, '再来一局'))
  await sleep(200)
  assert.equal(b.dialogs.at(-1), returned)
  assert.deepEqual(b.profile(), committed)
  const stash = button(returned, '打开仓库')
  b.chat(stash)
  await wait(() => b.currentWindow, 'stash window')
  b.chat(stash)
  await sleep(200)
  assert(b.currentWindow)
  assert.equal(b.profile().reports.length, 1)
  b.closeWindow(b.currentWindow)
  console.log('PASS one loss, secure cells excluded, deploy and stash shortcuts, duplicate and prior-connection tokens ignored')
}

async function watch (mode) {
  const key = mode[0]
  const [victim, mate, rival] = await Promise.all(['v', 'm', 'o'].map(k => login(key + k)))
  await victim.ask(`party invite ${mate.username}`, '已发出邀请')
  await mate.ask('party accept', '已加入小队')
  await victim.ask('queue proving NORMAL', '已加入匹配')
  await rival.ask('queue proving NORMAL', '已加入匹配')
  for (const bot of [victim, mate, rival]) await bot.expect('行动 #')
  await sleep(600)
  await mate.look(-Math.PI / 2, 0, true)
  mate.setControlState('forward', true)
  try { await wait(() => mate.entity.position.x > 16.5, 'separate teammate') } finally { mate.clearControlStates() }
  const before = victim.profile()
  assert(before.activeRaid && before.deployment)
  if (mode === 'failure') fs.writeFileSync(file(key + 'v') + '.unsaved', 'local fixture', { flag: 'wx' })
  for (let n = 0; n < 20 && clients.has(victim) && victim.profile().activeRaid; ++n) {
    const target = rival.entities[victim.entity.id]
    assert(target)
    await rival.lookAt(target.position.offset(0, 1.3, 0), true)
    await sleep(110)
    rival.attack(target)
    await sleep(520)
  }
  if (mode === 'failure') {
    await wait(() => !clients.has(victim), 'failed death settlement disconnect')
    assert.match(victim.failure?.message, /档案读写失败/)
    assert.deepEqual(victim.profile(), before)
    for (const bot of [victim, mate, rival]) {
      assert(!bot.lines.some(line => /本人结算|行动结算|正在观战队友/.test(line)))
      assert.equal(results(bot).length, 0)
    }
    await stop(victim._client.uuid)
    console.log('PASS failed death write never starts teammate viewing or sends a receipt')
    return
  }
  await victim.expect('行动中阵亡')
  await victim.expect('击杀回放')
  assert.equal(results(victim).length, 0)
  victim.setControlState('sneak', true)
  await sleep(220)
  victim.setControlState('sneak', false)
  await victim.expect('正在观战队友')
  assert.equal(victim.profile().reports.length, 1)
  assert.equal(results(victim).length, 0)
  assert.equal(results(mate).length, 0)
  assert.equal(results(rival).length, 0)
  if (mode === 'disconnect') {
    const back = await relog(victim, key + 'v')
    await back.ask('status', '大厅')
    await sleep(300)
    assert.equal(results(back).length, 0)
    await back.ask('report', '战报 #1')
    assert(!back.lines.some(line => line.startsWith('本人结算')))
    assert.equal(back.profile().reports.length, 1)
  } else {
    victim.chat('/cv leave')
    const dialog = await result(victim)
    assert(body(dialog).includes('行动中阵亡'))
    assert(body(dialog).includes('击败者 · ' + rival.username), body(dialog))
    victim.chat(dialog.exit_action.action.command)
    await victim.ask('status', '大厅')
    assert.equal(victim.profile().stats.deaths, 1)
    assert.equal(results(victim).length, 1)
  }
  for (const bot of [mate, rival]) await bot.ask('leave confirm', '已放弃')
  console.log('PASS death waits for replay and teammate viewing', mode)
}

async function run () {
  prepare()
  await start()
  if (process.argv.includes('--failed-receipt')) return watch('failure')
  await extractAndNavigate()
  await watch('return')
  await watch('disconnect')
  const lost = await login('lost')
  await lost.ask('queue proving NORMAL', '行动 #')
  lost.quit()
  await wait(() => !clients.has(lost) && !lost.profile().activeRaid && lost.profile().reports.length === 1, 'offline loss')
  const later = await login('lost')
  await later.ask('status', '大厅')
  assert.equal(results(later).length, 0)
  assert.equal(later.profile().reports.length, 1)
  const active = await login('void')
  await active.ask('queue proving NORMAL', '行动 #')
  await stop()
  await start()
  const restored = await login('void')
  await restored.ask('status', '大厅')
  assert.equal(results(restored).length, 0)
  assert.equal(restored.profile().reports.length, 0)
  assert.equal(restored.profile().loadout[3].id, 'gold_bar')
  console.log('PASS offline timeout and shutdown void never replay an old screen')
  const broken = await login('fail')
  await broken.ask('queue proving NORMAL', '行动 #')
  fs.writeFileSync(file('fail') + '.unsaved', 'local fixture', { flag: 'wx' })
  broken.chat('/cv leave confirm')
  await wait(() => !clients.has(broken), 'failed save disconnect')
  assert.match(broken.failure?.message, /档案读写失败/)
  assert.equal(results(broken).length, 0)
  assert.equal(broken.profile().reports.length, 0)
  await stop(broken._client.uuid)
  console.log('PASS failed durable write sends no settlement screen')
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
