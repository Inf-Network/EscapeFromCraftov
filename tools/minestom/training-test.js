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
const port = Number(process.env.PORT || 26224), host = '127.0.0.1'
assert([26224, 27729, 27908].includes(port))
const counterPack = process.argv.includes('--range-counter')
  ? require('./model-pack')(port, require('../../platform/minestom/src/main/resources/hud/atlas.json').sha1) : null
const tag = 'Tr' + randomBytes(4).toString('hex')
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
async function start (exported = true) {
  assert.deepEqual(listener(), [], `${port} busy`)
  log = ''
  stopped = false
  let java = '-Djava.awt.headless=true -Dminestom.chunk-view-distance=6'
  if (counterPack) {
    // Only the private JVM under this run's disposable directory enables the automation hook.
    fs.writeFileSync(path.join(cwd, 'logging.properties'), [
      'handlers=java.util.logging.ConsoleHandler', 'java.util.logging.ConsoleHandler.level=FINE',
      'net.infnetwork.snowball.craftov.minestom.Practice.level=FINE', 'java.util.logging.SimpleFormatter.format=%5$s%n'
    ].join('\n'), { flag: 'wx' })
    java += ' -Djava.util.logging.config.file=logging.properties'
  }
  server = spawn(path.join(root, 'platform/minestom/build/install/craftov/bin/craftov'), [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, JAVA_OPTS: java, ...counterPack?.env,
    HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port),
    CRAFTOV_CONTENT: exported ? content : 'none', CRAFTOV_WAIT_SECONDS: '3'
  } })
  server.once('close', () => { stopped = true })
  for (const stream of [server.stdout, server.stderr]) stream.setEncoding('utf8').on('data', chunk => { log += chunk })
  const ready = new RegExp(`^Done .*127\\.0\\.0\\.1:${port} maps=\\[(.*)\\]`, 'm')
  const maps = await wait(() => log.match(ready), 'own server', 45000)
  assert.equal(maps[1], exported ? 'chiyuan, proving, rustport' : 'proving')
  assert.deepEqual(listener(), [`p${server.pid}`, `n${host}:${port}`])
}
async function stop (crash = false) {
  if (!server || stopped) return
  if (crash) server.kill('SIGKILL')
  else server.stdin.end('stop\n')
  for (let i = 0; i < 200 && !stopped; i++) await sleep(100)
  if (!stopped) { server.kill('SIGKILL'); throw Error('shutdown timeout') }
  if (!crash) assert.equal(server.exitCode, 0)
  assert.doesNotMatch(log, /\bERROR\b|Exception|Practice failed|Preparing practice/)
  assert.deepEqual(listener(), [])
}
async function login (suffix, packed = false) {
  const username = tag + suffix
  const b = mineflayer.createBot({ host, port, username, version: '1.21.11', auth: 'offline', viewDistance: 6, logErrors: false })
  bots.push(b)
  if (counterPack) b._client.once('add_resource_pack', packet => { b.offer = packet })
  b.cues = require('./action-cues')(b)
  b.lines = []
  b.pages = []
  b.clears = 0
  b.states = []
  b.hudFrames = 0
  b.hudOffers = 0
  b.bars = []
  b.handUpdates = []
  if (counterPack) b._client.on('entity_update_attributes', packet => {
    if (packet.entityId !== b.entity?.id) return
    for (const property of packet.properties) {
      if (property.key !== 'generic.attack_speed') continue
      const own = property.modifiers.filter(mod => mod.uuid === 'craftov:hand_view')
      if (own.length || b.handUpdates.at(-1)) b.handUpdates.push(own.length)
    }
  })
  b.views = []
  b._client.on('abilities', packet => b.views.push(packet.walkingSpeed))
  b._client.on('action_bar', packet => {
    const value = simplify(packet.text)
    b.bars.push(typeof value === 'string' ? value : value.text)
  })
  b._client.on('custom_payload', p => {
    if (counterPack) return // Vanilla sessions, including the one accepting the pack.
    if (p.channel === 'craftov:hello') b._client.write('custom_payload', { channel: p.channel, data: Buffer.from([1]) })
    if (p.channel === 'craftov:hud_offer') {
      b.hudOffers++
      b._client.write('custom_payload', { channel: 'craftov:hud_ack', data: Buffer.from([1]) })
    }
    if (p.channel === 'craftov:hud') b.hudFrames++
    if (p.channel === 'craftov:state') b.states.push(p.data[0])
  })
  b._client.on('show_dialog', p => b.pages.push(simplify(p.dialog.data)))
  b._client.on('clear_dialog', () => { b.clears++ })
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
  if (counterPack) {
    const offer = await wait(() => b.offer, 'pack offer')
    assert.equal(offer.url, counterPack.env.CRAFTOV_PACK_URL)
    assert.equal(offer.hash, counterPack.env.CRAFTOV_PACK_SHA1)
    for (const result of packed ? [3, 4, 0] : [1]) b._client.write('resource_pack_receive', { uuid: offer.uuid, result })
    await wait(() => log.includes(`player=${username} status=${packed ? 'SUCCESSFULLY_LOADED' : 'DECLINED'}`), 'pack reply')
  }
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
async function tabs (players, isolated) {
  for (const viewer of players) for (const target of players) {
    const expected = viewer === target || (!isolated.includes(viewer) && !isolated.includes(target))
    await wait(() => Number(viewer.players[target.username]?.listed) === Number(expected),
      `${viewer.username} sees ${target.username} listed=${expected}`)
  }
}
async function privacy (a, b, mode, label) {
  await tabs([a, b], [a])
  await a.ask('/ac privateAdmin', '练习期间无法使用跨服频道')
  await a.ask('/sc', '练习期间无法使用跨服频道')
  await a.ask('/bc privateBuild', '练习期间无法使用跨服频道')
  await a.ask('/party leave', '练习期间无法操作小队')
  for (const cmd of ['skill', 'operator medic', 'tasks reroll 1', 'season claim 1', 'collection']) {
    await a.ask('/cv ' + cmd, '练习期间不可用')
  }
  assert.equal(a.hudOffers, 1)
  assert.equal(a.hudFrames, 0, 'private session leaked raid HUD')
  const marker = mode + randomBytes(3).toString('hex')
  const late = await login(mode)
  await tabs([a, b, late], [a])
  await wait(() => b.lines.some(l => l.includes('[+] ' + late.username)), 'lobby join notice')
  b.chat('public' + marker)
  await wait(() => late.lines.some(l => l.includes('public' + marker)), 'lobby delivery')
  a.chat('private' + marker)
  await a.ask('/cv status', label)
  late.quit()
  await wait(() => b.lines.some(l => l.includes('[-] ' + late.username)), 'lobby quit notice')
  assert(!a.lines.some(l => l.includes(marker) || l.includes(late.username)))
  assert(![b, late].some(bot => bot.lines.some(l => l.includes('private' + marker))))
  assert(!a.states.some(state => state === 2 || state === 3), 'practice reported as a raid')
  console.log('PASS private tab, lobby chat, notices, channel commands and non-raid state:', mode)
}
const confirmation = /^命中(?:固定|复位|移动)靶 · 共 \d+ 次$/
const tally = n => `命中 ${n} 次 · 第 9 格右键打开练习菜单`
async function score (bot, target, expected) {
  await bot.lookAt(target.position.offset(0, 1.2, 0), true)
  await sleep(180)
  const mark = bot.bars.length
  bot.swingArm('right')
  await wait(() => bot.bars.slice(mark).includes(expected), `immediate action bar ${expected}`, 750)
  assert.equal(bot.bars.at(-1), expected, 'a second writer replaced the hit')
  assert(!bot.lines.some(line => confirmation.test(line)), 'per-hit chat spam')
}

async function counterChecks () {
  const packed = await login('Packed', true), plain = await login('Plain')
  await packed.ask('/cv guide start', '已开启')
  await packed.page('/cv', '战术终端')
  await plain.ask('/cv guide skip', '已跳过')
  const enter = async bot => {
    await bot.ask('/cv range', '已进入个人靶场')
    const target = await wait(() => Object.values(bot.entities).find(e =>
      e.name === 'armor_stand' && e.position.x === 4.5 && e.position.z === -18), 'practice target')
    await sleep(800)
    return target
  }
  const [first, second] = await Promise.all([enter(packed), enter(plain)])
  await wait(() => packed.bars.at(-1)?.includes('检查 FOV 特效') && plain.bars.at(-1) === tally(0), 'initial objectives')
  const one = '命中固定靶 · 共 1 次'
  await score(packed, first, one)
  await packed.ask('/cv fov ok', '已确认')
  await wait(() => packed.bars.at(-1)?.startsWith('在靶场试装配件'), 'updated guide after confirmation', 3000)
  assert.deepEqual(packed.bars.slice(packed.bars.indexOf(one), -1), [one])
  assert(!plain.bars.includes(one))
  await score(plain, second, one)
  await plain.ask('/cv leave', '原配装已恢复')
  const again = await enter(plain)
  await wait(() => plain.bars.at(-1) === tally(0), 'clean re-entry')
  assert.equal(plain.bars[plain.bars.indexOf(one) + 1], '', 'leaving during confirmation did not clear the strip')
  await sleep(900)
  assert(!plain.bars.includes(tally(1)), 'old objective restored in the new session')
  await score(plain, again, one)
  const reset = Object.values(plain.entities).find(e => e.name === 'husk' && e.position.x === 14.5 && e.position.z === -18)
  const hits = [2, 3, 4].map(i => `命中复位靶 · 共 ${i} 次`)
  for (const expected of hits) await score(plain, reset, expected)
  await wait(() => plain.bars.at(-1) === tally(4), 'fallback objective restored', 3000)
  assert.deepEqual(plain.bars.slice(plain.bars.lastIndexOf(one)), [one, ...hits, tally(4)])
  assert.deepEqual(packed.bars.filter(line => confirmation.test(line)), [one])
  assert.deepEqual(log.split(/\r?\n/).filter(line => confirmation.test(line)), [one, one, one, ...hits])
  for (const bot of [packed, plain]) {
    assert(!bot.lines.some(line => confirmation.test(line)))
    await bot.ask('/cv leave', '原配装已恢复')
  }
  await count(0)
  assert.deepEqual(packed.handUpdates, [1, 0], 'repeated view update in one packed session')
  assert.deepEqual(plain.handUpdates, [1, 0, 1, 0], 'view survived exit or was resent on counters')
  console.log('PASS one hand view activation and removal per visit, no updates on six confirmations')
  console.log('PASS matching and declined pack, live guide, early exit, clean re-entry and six exact JUL FINE messages')
}
async function rangeTargets (a) {
  const find = (x, z) => Object.values(a.entities).find(e => ['armor_stand', 'husk'].includes(e.name) &&
    Math.abs(e.position.x - x) < 0.1 && e.position.z === z)
  const fixed = await wait(() => find(4.5, -18), 'fixed target')
  const reset = await wait(() => find(14.5, -18), 'reset target')
  const moving = await wait(() => Object.values(a.entities).find(e => e.name === 'husk' && e.position.x > 20), 'moving target')
  const start = moving.position.x
  await wait(() => Math.abs(moving.position.x - start) > 0.5, 'moving lane')
  await sleep(600)
  await a.lookAt(fixed.position.offset(0, 1.2, 0), true)
  const normal = a.views.at(-1)
  a.activateItem()
  await wait(() => a.views.at(-1) > normal, 'focused view')
  const page = await a.page('/cv range', '个人靶场')
  const paused = a.cues()
  assert.equal(paused.focus, 1)
  assert.equal(a.views.at(-1), normal, 'opening a dialog must immediately release focus')
  const from = a.lines.length, views = a.views.length, quiet = a.bars.length
  await sleep(800)
  a.activateItem()
  a.swingArm('right')
  await sleep(350)
  a.deactivateItem()
  assert(!a.views.slice(views).some(v => v > normal), 'dialog allowed focus')
  assert(!a.lines.slice(from).some(s => s.includes('命中固定靶')), 'dialog allowed primary action')
  assert(!a.bars.slice(quiet).some(s => confirmation.test(s)), 'dialog advanced the range counter')
  assert.deepEqual(a.cues(), paused, 'dialog generated feedback')
  a.chat(page.exit_action.action.command)
  await sleep(900)
  console.log('PASS menu cancels focus and blocks actions until closed')
  const expected = ['命中固定靶 · 共 1 次', ...[2, 3, 4].map(n => `命中复位靶 · 共 ${n} 次`)]
  const first = a.bars.length
  for (const [i, t] of [fixed, reset, reset, reset].entries()) await score(a, t, expected[i])
  await wait(() => reset.position.y < 64, 'target down')
  await wait(() => a.bars.at(-1) === tally(4), 'current objective after confirmation', 3000)
  assert.deepEqual(a.bars.slice(a.bars.indexOf(expected[0], first)), [...expected, tally(4)])
  assert(!expected.some(line => log.includes(line)), 'FINE confirmations leaked into the default server log')
  await wait(() => reset.position.y === 65, 'target back up')
  assert.deepEqual(a.cues(), { primary: 4, hit: 4, focus: 1, restored: 0, custom: 0, vanilla: 9, gold: 8, cyan: 16 })
  const beforeSwitch = a.cues()
  const bar = a.bars.length
  a._client.write('block_dig', { status: 4, location: new Vec3(0, 0, 0), face: 1, sequence: 1 })
  await wait(() => a.bars.slice(bar).includes('补充中'), 'pending supply action')
  assert.equal(a.bars.at(-1), '补充中', 'range refresh hid the fallback action')
  a.setQuickBarSlot(3)
  await sleep(150)
  a.setQuickBarSlot(0)
  await sleep(3500)
  assert.deepEqual(a.cues(), beforeSwitch, 'interrupted action reported a successful refill')
  console.log('PASS stationary, resetting and moving targets, four immediate private confirmations, latest objective and quiet logs')
}
async function course (a, b) {
  const courseStart = a.bars.length
  const first = await a.page('/cv deploy', '部署行动')
  await Promise.all([a.ask(button(first, '训练行动'), '已进入训练行动'), b.ask('/cv training', '已进入训练行动')])
  await count(2)
  const targets = bot => Object.values(bot.entities).filter(e => e.name === 'husk').sort((x, y) => x.position.x - y.position.x)
  await wait(() => targets(a).length === 3 && targets(b).length === 3, 'private entities')
  assert(!targets(a).some(x => b.entities[x.id]))
  assert.equal(block(a, 15, 65, 10).name, 'iron_bars')
  await walk(a, 9, 10.5)
  const crate = await a.page(() => a.activateBlock(block(a, 11, 65, 10)), '训练物资箱')
  const claim = button(crate, '领取全部')
  await a.ask(claim, '虚拟目标 0/3')
  await wait(() => block(a, 15, 65, 10)?.name === 'air', 'first gate')
  assert.equal(block(b, 15, 65, 10).name, 'iron_bars')
  b.chat(claim)
  await b.ask('/cv status', '搜索前方物资箱')
  console.log('PASS two solo instances, real map, separate gates, targets and crate actions')
  await b.ask('/cv leave', '原配装已恢复')
  await b.ask('/cv training', '训练场正在重置')
  await privacy(a, b, 'course', '训练行动')
  await walk(a, 30.5, 10.5)
  await walk(a, 30.5, 5.5)
  const before = a.cues(), observer = b.cues()
  a.swingArm('right')
  await wait(() => a.lines.some(s => s.includes('请先按住右键聚焦虚拟目标')), 'unconfirmed trial')
  assert.deepEqual(a.cues(), before, 'rejected trial emitted a cue')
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
  await wait(() => a.cues().restored === before.restored + 1, 'successful refill sound')
  const cues = a.cues()
  assert.equal(cues.primary - before.primary, 3)
  assert.equal(cues.hit - before.hit, 3)
  assert.equal(cues.focus - before.focus, 3, 'held input repeated a focus cue')
  assert.equal(cues.gold - before.gold, 6)
  assert.equal(cues.cyan - before.cyan, 12)
  assert.equal(cues.custom, 0)
  assert.deepEqual(b.cues(), observer, 'another instance received private feedback')
  console.log('PASS private vanilla fallback cues, rejected trial and confirmed practice hits', cues)
  console.log('PASS three distinct focused game interactions and refill')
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
  const beforeExit = a.bars.length
  await wait(() => a.lines.some(s => s.includes('训练撤离成功')), 'departure', 13000)
  assert(a.bars.slice(beforeExit).includes(''), 'course did not clear action bar')
  assert(!a.bars.slice(courseStart).some(line => confirmation.test(line)), 'range hit escaped into training')
  await a.ask('/cv status', '大厅')
  await count(0)
  console.log('PASS simulated recovery, original lever countdown and successful extraction')
}
function checkBriefing (page, number) {
  assert.equal(page.title.text, `新手指引 · ${number}/3`)
  const actions = [...(number > 1 ? ['上一页'] : []), ...(number < 3 ? ['下一页'] : []), '开始指引', '跳过指引']
  assert.deepEqual(page.actions.map(x => x.label), actions)
  assert.equal(page.columns, actions.length)
  assert(page.columns * Math.max(...page.actions.map(x => x.width ?? 150)) + (page.columns - 1) * 10 <= 300)
  assert.equal(page.exit_action.label, '关闭')
  const commands = [...page.actions, page.exit_action].map(x => x.action.command)
  assert(commands.every(cmd => cmd.startsWith('/cv ui ')))
  assert.equal(new Set(commands).size, commands.length)
  const blocks = Array.isArray(page.body) ? page.body : [page.body]
  assert.equal(blocks.length, 1)
  assert.equal(blocks[0].width, 288)
  const text = JSON.stringify(blocks[0])
  assert(text.includes(['行动目标', '行动规则', '游戏操作'][number - 1]))
  assert(text.includes('进度 0/6 · 完成奖励 ◈20,000'))
  for (let i = 1; i <= 6; i++) assert.equal(text.includes(`· ${i}. `), Math.ceil(i / 2) === number)
}

async function briefing () {
  const first = await login('C')
  const original = first.read()
  const intro = await wait(() => first.pages[0], 'first login briefing')
  checkBriefing(intro, 1)
  const second = await first.page(button(intro, '下一页'), '2/3')
  checkBriefing(second, 2)
  first.chat(button(intro, '跳过指引'))
  const third = await first.page(button(second, '下一页'), '3/3')
  checkBriefing(third, 3)
  const back = await first.page(button(third, '上一页'), '2/3')
  const start = await first.page(button(back, '上一页'), '1/3')
  const cleared = first.clears
  first.chat(start.exit_action.action.command)
  await wait(() => first.clears > cleared, 'close without answering')
  first.chat(button(start, '开始指引'))
  await first.ask('/cv status', '大厅')
  assert.deepEqual(first.read(), original)
  first.quit()
  await sleep(450)

  const again = await login('C')
  checkBriefing(await wait(() => again.pages[0], 'unanswered briefing on reconnect'), 1)
  for (const n of [1, 2, 3]) checkBriefing(await again.page(`/cv guide ${n}`, `${n}/3`), n)
  const count = again.pages.length
  await again.ask('/cv guide 4', '/cv guide [1|2|3|start|skip]')
  assert.equal(again.pages.length, count)
  const page = await again.page('/cv guide 2', '2/3')
  again.chat(button(second, '跳过指引')) // stale connection, same player and page
  again.chat(button(page, '开始指引'))
  again.chat(button(page, '开始指引'))
  again.chat(button(page, '跳过指引'))
  await wait(() => again.lines.includes('已开启新手指引。'), 'accepted once')
  await again.ask('/cv status', '大厅')
  assert.equal(again.lines.filter(s => s.includes('已开启新手指引') || s.includes('已跳过指引')).length, 1)
  assert.deepEqual(again.read(), { ...original, briefed: true })
  again.quit()
  await sleep(450)
  const answered = await login('C')
  await answered.ask('/cv status', '大厅')
  assert.equal(answered.pages.length, 0, 'answered briefing reopened')
  answered.quit()
  await sleep(450)
  console.log('PASS short briefing: all page links, direct commands, close, reconnect, stale and duplicate actions')
}
async function exercise () {
  await briefing()
  const a = await login('A')
  const b = await login('B')
  const before = holdings(a), cash = a.read().money, second = holdings(b)
  const intro = await wait(() => a.pages[0], 'auto briefing')
  await a.ask(button(intro, '跳过指引'), '已跳过')
  assert(a.read().briefed && a.read().guideMuted)
  await b.ask('/cv guide start', '已开启')
  await a.ask('/cv queue training', '无效地图')
  const menu = await a.page('/cv', '战术终端')
  await a.page(button(menu, '新手指引'), '新手指引')
  await a.ask(button(await a.page('/cv', '战术终端'), '个人靶场'), '已进入个人靶场')
  await count(1)
  await privacy(a, b, 'range', '个人靶场')
  const parallel = await login('Peer')
  await parallel.ask('/cv range', '已进入个人靶场')
  await count(2)
  const isolated = parallel.cues()
  await rangeTargets(a)
  assert(![parallel, b].some(p => [...p.lines, ...p.bars].some(s => confirmation.test(s))), 'counter leaked across instances')
  assert.deepEqual(parallel.cues(), isolated, 'same position in a different instance received cues')
  parallel.quit()
  await count(1)
  console.log('PASS interrupted refill, overlapping private instances and no cross-instance sound or markers')
  await a.ask('/cv secure', '练习期间不可用')
  await a.ask('/cv trader', '练习期间不可用')
  await a.ask('/cv fov ok', '已确认')
  const range = await a.page(() => use(a, 8), '个人靶场')
  await a.ask(button(range, '试装配件'), '已试装配件')
  await wait(() => a.read().tutorialMask === 39, 'four steps')
  assert.equal(a.read().money, cash)
  assert.deepEqual(holdings(a), before)
  const beforeExit = a.bars.length
  await a.ask(button(await a.page('/cv range', '个人靶场'), '返回大厅'), '原配装已恢复')
  assert(a.bars.slice(beforeExit).includes(''), 'range did not clear action bar')
  await count(0)
  await tabs([a, b], [])
  a.chat('backInLobby')
  await wait(() => b.lines.some(l => l.includes('[大厅]') && l.includes('backInLobby')), 'restored lobby chat')
  console.log('PASS briefing, terminal, range, muted progress and blocked profile actions')
  await course(a, b)
  await tabs([a, b], [])
  assert(!a.states.some(state => state === 2 || state === 3))
  const arrivals = () => b.lines.filter(l => l.includes('[+] ' + a.username)).length
  const beforeQuit = arrivals()
  await wait(() => a.read().tutorialDone, 'guide reward')
  assert.equal(a.read().tutorialMask, 63)
  assert.equal(a.read().money, cash + 20000)
  assert.deepEqual(holdings(a), before)
  assert.deepEqual(holdings(b), second)
  assert(!b.read().tutorialMask)
  const completed = await a.page('/cv deploy', '部署行动')
  assert(!completed.actions.some(x => x.label === '训练行动'))
  await a.ask('/cv range', '已进入个人靶场')
  const saved = a.read()
  a.quit()
  await sleep(450)
  const again = await login('A')
  await again.ask('/cv status', '大厅')
  await count(0)
  assert.deepEqual(again.read(), saved)
  await again.ask('/cv training', '已进入训练行动')
  again.quit()
  await sleep(450)
  const final = await login('A')
  await final.ask('/cv status', '大厅')
  await count(0)
  assert.deepEqual(final.read(), saved)
  await tabs([final, b], [])
  assert.equal(arrivals(), beforeQuit + 2, 'reconnect must announce exactly once per new lobby login')
  assert(!b.lines.some(l => l.includes('[-] ' + a.username)), 'private disconnect leaked into lobby')
  console.log('PASS one bonus, unchanged holdings, range and course disconnect/reconnect')
  await final.ask('/cv range', '已进入个人靶场')
  await b.ask('/cv training', '已进入训练行动')
  const other = b.read()
  await stop()
  await start()
  const rangeRestart = await login('A')
  assert.deepEqual(rangeRestart.read(), saved)
  const restarted = await login('B')
  assert.deepEqual(restarted.read(), other)
  await restarted.ask('/cv training', '已进入训练行动')
  await stop(true)
  // Map-specific daily contracts are replaced if a restart removes their map. Compare
  // every profile field with the same map set before testing the empty installation.
  await start()
  const recovered = await login('B')
  assert.deepEqual(recovered.read(), other)
  await stop()
  await start(false)
  const old = await login('F')
  await old.ask('/cv training', '训练场暂时不可用')
  await old.ask('/cv operator medic', '已选择干员 白鸮')
  const original = old.read()
  await old.ask('/cv range', '已进入个人靶场')
  old.setControlState('sneak', true)
  await sleep(250)
  old._client.write('block_dig', { status: 6, location: new Vec3(0, 0, 0), face: 0, sequence: 0 })
  await sleep(250)
  old.setControlState('sneak', false)
  await old.ask('/cv leave', '原配装已恢复')
  assert.equal(old.hudFrames, 0)
  assert.deepEqual(old.read(), { ...original, tutorialMask: original.tutorialMask | 2 })
  console.log('PASS normal stop, abrupt process loss, no compensation and no-template fallback')
  await old.ask('/cv queue proving', '行动 #')
  await wait(() => old.hudFrames > 0 && old.states.at(-1) === 2, 'negotiated raid HUD')
  const raid = await old.page('/cv', '行动终端')
  await old.ask(button(raid, '释放技能'), '技能 · 急救脉冲')
  await old.ask('/cv leave confirm', '已放弃')
  await wait(() => old.states.at(-1) === 0, 'returned to lobby')
  const frames = old.hudFrames
  await old.ask('/cv range', '已进入个人靶场')
  await sleep(600)
  assert.equal(old.hudFrames, frames)
  await old.ask('/cv leave', '原配装已恢复')
  console.log('PASS private range to raid to range, INF HUD and operator terminal')
}
async function smoke (exported) {
  const bot = spawn(process.execPath, [path.join(__dirname, 'smoke.js'), ...(exported ? ['--exported'] : [])], {
    cwd, stdio: 'inherit', env: { PATH: process.env.PATH, PORT: String(port), SERVER_DIR: cwd }
  })
  const code = await new Promise(resolve => bot.once('exit', resolve))
  assert.equal(code, 0, 'deployment smoke failed')
}
async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'use a linked worktree')
  fs.accessSync(path.join(content, 'maps/training.yml'))
  cwd = fs.mkdtempSync(path.join(root, 'build/training-'))
  try {
    await start()
    if (counterPack) await counterChecks()
    else if (process.argv.includes('--smoke')) {
      await smoke(true)
      await stop()
      await start(false)
      await smoke(false)
    } else await exercise()
  } finally {
    for (const b of bots) b.quit()
    await stop()
    if (stopped) fs.rmSync(cwd, { recursive: true, force: true })
  }
}
run().catch(error => {
  console.error(error, log?.slice(-1800))
  for (const b of bots) console.error(b.username, b.entity?.position, b.lines.slice(-6))
  process.exitCode = 1
})
