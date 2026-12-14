// After installDist and npm ci in tools/bot. All test data lives under this worktree's build/.
const fs = require('node:fs')
const path = require('node:path')
const { spawn, spawnSync } = require('node:child_process')
const { createRequire } = require('node:module')
const { randomBytes } = require('node:crypto')
const { setTimeout: sleep } = require('node:timers/promises')
const assert = require('node:assert/strict')
const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.resolve(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { Vec3 } = fromBot('vec3')
const { simplify } = fromBot('prismarine-nbt')
const port = 26395, host = '127.0.0.1'
const tag = 'Sum' + randomBytes(4).toString('hex')
const content = path.join(root, 'build/world-content')
const bots = []
let cwd, server, log, stopped

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(s => /^[pn]/.test(s))
}
async function wait (check, what, timeout = 10000) {
  const end = Date.now() + timeout
  while (true) {
    const result = check()
    if (result) return result
    if (Date.now() >= end || stopped) throw Error(`Timeout waiting for ${what}`)
    await sleep(35)
  }
}
async function start () {
  assert.deepEqual(listener(), [], '26395 busy')
  log = ''
  stopped = false
  server = spawn(path.join(root, 'platform/minestom/build/install/craftov/bin/craftov'), [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, JAVA_OPTS: '-Djava.awt.headless=true -Dminestom.chunk-view-distance=6',
    HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port),
    CRAFTOV_CONTENT: 'content', CRAFTOV_WAIT_SECONDS: '3'
  } })
  server.once('close', () => { stopped = true })
  for (const stream of [server.stdout, server.stderr]) stream.setEncoding('utf8').on('data', chunk => { log += chunk })
  const maps = await wait(() => log.match(/^Done .*127\.0\.0\.1:26395 maps=\[(.*)\]/m), 'own server', 45000)
  assert.equal(maps[1], 'proving')
  assert.deepEqual(listener(), [`p${server.pid}`, `n${host}:${port}`])
}
async function stop () {
  if (!server || stopped) return
  server.stdin.end('stop\n')
  for (let i = 0; i < 200 && !stopped; i++) await sleep(100)
  if (!stopped) { server.kill('SIGKILL'); throw Error('shutdown timeout') }
  assert.equal(server.exitCode, 0)
  assert.doesNotMatch(log, /\bERROR\b|Exception|Practice failed|Preparing practice/)
  assert.deepEqual(listener(), [])
}
async function login (suffix) {
  assert.deepEqual(listener(), [`p${server.pid}`, `n${host}:${port}`])
  const username = tag + suffix
  const b = mineflayer.createBot({ host, port, username, version: '1.21.11', auth: 'offline', viewDistance: 6, logErrors: false })
  bots.push(b)
  b.lines = []
  b.pages = []
  b.once('end', () => { b.ended = true })
  b._client.on('show_dialog', p => b.pages.push(simplify(p.dialog.data)))
  b.on('messagestr', (line, type) => { if (type !== 'game_info') b.lines.push(line) })
  b.on('error', e => { if (e.code !== 'ECONNRESET') console.error(e) })
  b.on('kicked', reason => b.lines.push(JSON.stringify(reason)))
  b.read = () => {
    const file = path.join(cwd, 'minestom-data/players', b._client.uuid + '.json')
    return fs.existsSync(file) ? JSON.parse(fs.readFileSync(file)) : null
  }
  b.ask = async (cmd, text) => {
    const from = b.lines.length
    b.chat(cmd)
    return wait(() => b.lines.slice(from).find(s => s.includes(text)), text)
  }
  b.page = async (cmd, title) => {
    const from = b.pages.length
    if (typeof cmd === 'function') await cmd()
    else b.chat(cmd)
    return wait(() => b.pages.slice(from).find(p => p.title.text.includes(title)), title)
  }
  await wait(() => b.lines.some(s => s.includes('独立测试档案')) && b.read()?.receivedStarter, username)
  return b
}
function button (page, label) {
  const cmd = page.actions?.find(x => x.label === label)?.action.command
  assert(cmd, `missing ${label} on ${JSON.stringify(page)}`)
  return cmd
}
function holdings (b) {
  const { tutorialMask, tutorialDone, briefed, guideMuted, money, ...rest } = b.read()
  assert(!rest.activeRaid && !rest.deployment && !rest.luck?.deployed)
  return rest
}
const block = (b, x, y, z) => b.blockAt(new Vec3(x, y, z))
async function walk (b, x, z) {
  const pos = b.entity.position
  await b.look(Math.atan2(pos.x - x, pos.z - z), 0, true)
  b.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(b.entity.position.x - x, b.entity.position.z - z) < 0.35, `walk to ${x},${z}`, 15000)
  } finally { b.clearControlStates() }
  await sleep(300)
}
async function use (b, slot) {
  b.setQuickBarSlot(slot)
  await sleep(250)
  b.activateItem()
  await sleep(200)
  b.deactivateItem()
}
async function count (n) {
  const from = log.length
  let next = 0
  await wait(() => {
    if (Date.now() > next) { server.stdin.write('list\n'); next = Date.now() + 250 }
    return log.slice(from).includes(`活动对局 0 · 保留席位 0 · 练习实例 ${n}`)
  }, `registered practice instances ${n}`)
}

const summaries = bot => bot.pages.filter(p => p.title.text.startsWith('训练结算'))
function verify (bot, result, progress, count = 1) {
  const pages = summaries(bot)
  assert.equal(pages.length, count, `${bot.username} duplicate or missing summary`)
  const summary = pages.at(-1)
  assert(summary.title.text.includes(result), JSON.stringify(summary.title))
  const text = JSON.stringify(summary.body)
  assert(text.includes(`完成 ${progress}/6`), text)
  assert(text.includes('训练不计战绩') && text.includes('原配装已恢复'))
  assert.equal((text.match(/已完成  [1-6]\./g) || []).length, progress)
  assert.equal((text.match(/未完成  [1-6]\./g) || []).length, 6 - progress)
  assert(!bot.pages.some(p => p.title.text.startsWith('行动结算')))
  assert(!text.includes('排位分') && !text.includes('净收益'))
  assert(summary.body.every(row => row.width <= 288))
  assert((summary.columns ?? 2) * Math.max(...summary.actions.map(x => x.width ?? 150)) + 20 <= 300)
  for (const label of ['打开仓库', '新手指引', '开始行动']) button(summary, label)
  assert.equal(summary.exit_action.label, '返回大厅')
  return summary
}

async function takeSupplies (a) {
  await walk(a, 9, 10.5)
  const crate = await a.page(() => a.activateBlock(block(a, 11, 65, 10)), '训练物资箱')
  await a.ask(button(crate, '领取全部'), '虚拟目标 0/3')
  await wait(() => block(a, 15, 65, 10)?.name === 'air', 'first gate')
}

async function complete (a, count) {
  const targets = bot => Object.values(bot.entities).filter(e => e.name === 'husk').sort((x, y) => x.position.x - y.position.x)
  await wait(() => targets(a).length === 3, 'private training room')
  await takeSupplies(a)
  await walk(a, 30.5, 10.5)
  await walk(a, 30.5, 5.5)
  for (const [i, target] of targets(a).entries()) {
    const from = a.lines.length
    await a.lookAt(target.position.offset(0, 1.2, 0), true)
    for (let n = 0; n < 6; n++) { a.activateItem(); await sleep(120) }
    a.swingArm('right')
    await sleep(160)
    a.deactivateItem()
    await wait(() => a.lines.slice(from).some(s => s.includes(i === 2 ? '按 Q 补充' : `虚拟目标 ${i + 1}/3`)), `target ${i}`)
  }
  a._client.write('block_dig', { status: 4, location: new Vec3(0, 0, 0), face: 1, sequence: 1 })
  await wait(() => block(a, 45, 65, 10)?.name === 'air', 'second gate')
  await walk(a, 30.5, 10.5)
  await walk(a, 53.5, 10.5)
  await a.ask('/cv vitals', '模拟受创')
  await use(a, 4)
  await use(a, 5)
  await wait(() => block(a, 60, 65, 10)?.name === 'air', 'third gate')
  await walk(a, 65.5, 10.5)
  await walk(a, 65.5, 7.5)
  await a.activateBlock(block(a, 65, 66, 5))
  await wait(() => a.lines.some(s => s.includes('绿色撤离区')), 'lever')
  await walk(a, 74.5, 10.5)
  await wait(() => summaries(a).length === count, 'training arrival', 16000)
  const summary = verify(a, '训练完成', 6, count)
  assert(JSON.stringify(summary.body).includes('点亮虚拟目标 3/3'))
  assert(JSON.stringify(summary.body).includes('处理模拟伤势 2/2'))
  return summary
}

async function disconnect (bot) {
  bot.quit()
  await wait(() => bot.ended, 'logout')
  await sleep(300)
}

async function exercise () {
  const [a, b, c, d] = await Promise.all(['A', 'B', 'C', 'D'].map(login))
  const original = holdings(a), cash = a.read().money
  const before = [b, c, d].map(bot => bot.read())
  await Promise.all([b, c, d].map(bot => bot.ask('/cv training', '已进入训练行动')))
  await takeSupplies(c)
  await c.page('/cv', '训练行动')
  const menu = await b.page('/cv', '训练行动')
  const leave = button(menu, '返回大厅')
  b.chat(leave)
  b.chat(leave)
  await wait(() => summaries(b).length, 'menu exit')
  const partial = verify(b, '主动退出', 0)
  assert.equal(summaries(a).length + summaries(c).length + summaries(d).length, 0)
  const link = button(partial, '新手指引')
  const other = await a.page('/cv', '战术终端')
  a.chat(link)
  const guide = await b.page(link, '新手指引')
  b.chat(button(partial, '开始行动'))
  await sleep(250)
  assert.equal(a.pages.at(-1), other)
  assert.equal(b.pages.at(-1), guide)
  assert.deepEqual(b.read(), before[0])
  await b.ask('/cv training', '训练场正在重置')
  await disconnect(b)
  const back = await login('B')
  const fresh = await back.page('/cv', '战术终端')
  back.chat(link)
  await sleep(200)
  assert.equal(back.pages.at(-1), fresh)
  assert.equal(summaries(back).length, 0)
  console.log('PASS personal menu exit, double click, foreign and prior-connection tokens, unchanged profile')

  await disconnect(d)
  const returned = await login('D')
  await returned.ask('/cv status', '大厅')
  assert.deepEqual(returned.read(), before[2])
  assert.equal(summaries(returned).length, 0)
  await a.ask('/cv range', '已进入个人靶场')
  await a.ask('/cv fov ok', '已确认')
  const range = await a.page('/cv range', '个人靶场')
  await a.ask(button(range, '试装配件'), '已试装配件')
  await a.ask('/cv leave', '原配装已恢复')
  assert.equal(summaries(a).length, 0)
  await wait(() => a.read().tutorialMask === 39, 'initial guide bits')
  console.log('PASS disconnect discards course, private range returns without a training page')

  const deploy = await a.page('/cv deploy', '部署行动')
  await a.ask(button(deploy, '训练行动'), '已进入训练行动')
  const win = await complete(a, 1)
  const next = await a.page(button(win, '开始行动'), '部署行动')
  a.chat(button(win, '打开仓库'))
  await sleep(200)
  assert.equal(a.pages.at(-1), next)
  assert(!a.currentWindow)
  assert(!next.actions.some(x => x.label === '训练行动'))
  assert.equal(a.read().reports?.length ?? 0, 0)
  await wait(() => a.read().tutorialDone, 'guide paid')
  assert.equal(a.read().money, cash + 20000)
  assert.deepEqual(holdings(a), original)
  console.log('PASS all six lessons, original guide reward once, deployment preview without queueing')

  await wait(() => summaries(c).length, 'one-minute real course timeout', 70000)
  const timeout = verify(c, '训练超时', 1)
  assert(JSON.stringify(timeout.body).includes('用时 1分0秒'))
  assert(JSON.stringify(timeout.body).includes('下次训练重点 · 点亮虚拟目标'))
  assert.deepEqual(c.read(), before[1])
  c.chat(button(timeout, '打开仓库'))
  await wait(() => c.currentWindow, 'stash after timeout')
  c.closeWindow(c.currentWindow)
  await count(0)
  console.log('PASS real timeout replaces the course menu, preserves partial progress and opens stash')

  const beforeLeft = back.read()
  await back.ask('/cv training', '已进入训练行动')
  await takeSupplies(back)
  const left = await back.page('/cv leave', '主动退出')
  assert.equal(verify(back, '主动退出', 1), left)
  assert.deepEqual(back.read(), beforeLeft)
  // Leave a live result page open across disconnect; its unused actions must expire too.
  const unused = button(left, '开始行动')
  await disconnect(back)
  const rejoined = await login('B')
  const current = await rejoined.page('/cv', '战术终端')
  rejoined.chat(unused)
  await sleep(250)
  assert.equal(rejoined.pages.at(-1), current)
  assert.equal(summaries(rejoined).length, 0)
  assert.deepEqual(rejoined.read(), beforeLeft)
  const paid = a.read()
  await a.ask('/cv training', '已进入训练行动')
  const again = await complete(a, 2)
  a.chat(again.exit_action.action.command)
  await a.ask('/cv status', '大厅')
  assert.deepEqual(a.read(), paid)
  assert.equal(a.read().reports?.length ?? 0, 0)
  assert.equal(a.lines.filter(line => line.includes('新手指引完成！奖励')).length, 1)
  await count(0)
  console.log('PASS command exit, second full run, no repeat reward, report, score or inventory change')
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  cwd = fs.mkdtempSync(path.join(root, 'build/training-summary-'))
  try {
    const maps = path.join(cwd, 'content/maps')
    fs.mkdirSync(maps, { recursive: true })
    for (const template of ['craftov_lobby', 'craftov_tpl_training', 'craftov_tpl_proving']) {
      fs.cpSync(path.join(content, 'templates', template), path.join(cwd, 'content/templates', template), { recursive: true })
    }
    fs.copyFileSync(path.join(content, 'maps/proving.yml'), path.join(maps, 'proving.yml'))
    const training = fs.readFileSync(path.join(content, 'maps/training.yml'), 'utf8')
      .replace(/^raid-minutes: .+$/m, 'raid-minutes: 1')
    assert.match(training, /^raid-minutes: 1$/m)
    fs.writeFileSync(path.join(maps, 'training.yml'), training)
    await start()
    await exercise()
  } finally {
    for (const b of bots) if (!b.ended) b.quit()
    await stop()
    if (stopped) fs.rmSync(cwd, { recursive: true, force: true })
  }
}
run().catch(error => {
  console.error(error, log?.slice(-1800))
  for (const b of bots) console.error(b.username, b.entity?.position, b.lines.slice(-5))
  process.exitCode = 1
})
