// node tools/minestom/rewards-test.js [--pack] after installDist and export_maps.py.
const rewardsWindow = require('./rewards-window')
const assert = require('node:assert/strict')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const os = require('node:os')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const port = Number(process.env.PORT || 26223)
assert([26223, 26224, 26245, 26930, 26931, 27081, 27082].includes(port))
const args = process.argv.slice(2)
assert(args.length === 0 || (args.length === 1 && args[0] === '--pack'), 'Usage: rewards-test.js [--pack]')
const packed = args.length === 1
const modelPack = require('./model-pack')(port)
const prefix = 'rw' + randomBytes(4).toString('hex')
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
  return result.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

async function start (exported = false) {
  assert(!server || server.closed)
  assert.deepEqual(listener(), [], 'loopback port busy')
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    ...(packed ? modelPack.env : {}),
    ...require('./spawn-fixture'), CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '5',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: exported ? 'exported' : 'content'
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

async function stop (crash = false) {
  server.stopping = true
  const child = server.child
  if (crash) assert(child.kill('SIGKILL'))
  else child.stdin.write('stop\n')
  await wait(() => server.closed && !clients.size, 'shutdown', 30000)
  if (crash) assert.equal(child.signalCode, 'SIGKILL')
  else assert.equal(child.exitCode, 0)
}

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(prefix + suffix) + '.json')
}

async function login (suffix) {
  assert.deepEqual(listener(), [`p${server.child.pid}`, `n127.0.0.1:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  const ready = packed ? modelPack.attach(bot) : () => bot.inventory.slots[44]?.componentMap.get('item_model')?.data === 'minecraft:compass'
  clients.add(bot)
  bot.lines = []
  bot.chimes = []
  bot._client.on('sound_effect', ({ sound, soundCategory, volume, pitch }) => {
    // Lobby arrivals use the player category, not the pass's master channel.
    if (soundCategory !== 'master') return
    const fallback = 'minecraft:entity.player.levelup'
    const key = sound.data?.soundName || (sound.soundId === bot.registry.soundsByName['entity.player.levelup'].id - 1 && fallback)
    if (key === 'craftov:ui.levelup' || key === fallback) bot.chimes.push([key, Math.round(volume * 10), Math.round(pitch * 10)])
  })
  bot.dialogs = []
  bot.opened = new WeakSet()
  bot.on('windowOpen', window => bot.opened.add(window))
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
  await wait(ready, 'terminal model for ' + username)
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

function reminders (bot, ...tiers) {
  assert.deepEqual(bot.lines.filter(s => s.includes('赛季通行证升至')), tiers.map(([tier, count]) =>
    `赛季通行证升至第 ${tier} 级！新增 ${count} 档奖励，回大厅输入 /cv season 领取。`))
  assert.deepEqual(bot.chimes, tiers.map(() => [packed ? 'craftov:ui.levelup' : 'minecraft:entity.player.levelup', 8, 12]))
}

function task (kind, target, reward, extra = {}) {
  return { kind, target, progress: 0, reward, xp: 300 + Math.floor(reward / 40), done: false, ...extra }
}

function seed (suffix, fields = {}) {
  const name = prefix + suffix
  fs.writeFileSync(file(suffix), JSON.stringify({
    name, uuid: nameToMcOfflineUUID(name), receivedStarter: true, money: 150000, level: 8,
    seasonId: 'S1', seasonXp: 3000, taskDay: Math.floor((Date.now() - 14400000) / 86400000),
    tasks: [task('SEARCH', 2, 1800), task('EXTRACT', 1, 7000), task('PLAYER_KILL', 2, 32000)],
    loadout: { 3: { id: 'gold_bar', amount: 1 } }, ...fields
  }), { flag: 'wx' })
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

async function twice (bot, token, reply) {
  const index = bot.lines.length
  bot.chat(token)
  bot.chat(token)
  await bot.expect(reply, index)
  bot.chat(token)
  await bot.ask('status', '大厅')
  assert.equal(bot.lines.slice(index).filter(line => line.includes(reply)).length, 1)
}

async function importedDailies () {
  const old = JSON.parse(fs.readFileSync(file('h'), 'utf8'))
  const bot = await login('h')
  const dialog = await page(bot, '/cv tasks', '每日任务')
  assert(!dialog.actions.some(a => a.label === '更换任务 1'))
  assert(button(dialog, '更换任务 2'))
  assert(button(dialog, '更换任务 3'))
  const saved = await wait(() => {
    const current = bot.profile()
    return current.tasks[1].kind !== 'MELEE_KILL' && current
  }, 'free replacement of an imported objective')
  assert.deepEqual(saved.tasks[0], old.tasks[0])
  assert.deepEqual(saved.tasks[2], old.tasks[2])
  assert.equal(saved.taskDay, old.taskDay)
  assert.equal(saved.money, 127)
  assert.equal(saved.stats.tasks_done, 1)
  assert.equal(saved.seasonXp, old.seasonXp)
  assert(['PLAYER_KILL', 'EXTRACT', 'EXTRACT_VALUE', 'AI_KILL', 'BOSS_KILL'].includes(saved.tasks[1].kind))
  assert.equal(saved.tasks[1].progress, 0)
  assert.equal(saved.tasks[1].done, false)
  await stop()
  await start()
  const returning = await login('h')
  await page(returning, '/cv tasks', '每日任务')
  await stop()
  const again = JSON.parse(fs.readFileSync(file('h'), 'utf8'))
  for (const field of ['tasks', 'taskDay', 'money', 'level', 'xp', 'seasonXp', 'stats']) {
    assert.deepEqual(again[field], saved[field], `unexpected ${field} after restarting`)
  }
  console.log('PASS same-day legacy replacement, retained progress, no debit or new reward, unchanged after restart')
}

async function terminal () {
  const a = await login('a')
  const stranger = await login('b')
  const home = await page(a, '/cv', '战术终端')
  const labels = ['开始行动', '仓库', '安全箱', '小队', '操作说明', '商人', '免费补给', '每日任务', '赛季通行证',
    '收藏室', '排位战绩', '干员', '邮件', '个人战报', '暂存箱']
  assert.equal(new Set(labels.map(label => button(home, label))).size, labels.length)
  const old = button(home, '每日任务')
  const first = await page(a, button(home, '赛季通行证'), '赛季通行证')
  assert(!Array.isArray(first.body))
  assert(JSON.stringify(first.body).includes('第 8 级'))
  assert(!first.actions.some(a => a.label === '领取第 4 级'))
  const second = await page(a, button(first, '下一页'), '赛季通行证')
  assert(JSON.stringify(second.body).includes('第 9 级'))
  assert(!second.actions.some(a => a.label.startsWith('领取')))
  const season = await page(a, button(second, '上一页'), '赛季通行证')
  a.chat(button(first, '领取第 2 级'))
  a.chat(old)
  const take = button(season, '领取第 3 级')
  stranger.chat(take)
  await stranger.ask('status', '大厅')
  assert.deepEqual(stranger.profile().seasonClaimed, [])
  await twice(a, take, '已领取通行证第 3 级')
  assert.deepEqual(a.profile().mailbox.map(i => [i.id, i.amount]), [['medkit_s', 1], ['medkit_s', 1]])
  await a.ask('season claim 3', '已经领取过')
  await a.ask('season claim 4', '尚未解锁')
  await twice(a, '/cv season claim 1', '已领取通行证第 1 级')
  assert.equal(a.profile().money, 153400)
  const tasks = await page(a, button(await page(a, '/cv', '战术终端'), '每日任务'), '每日任务')
  const previous = a.profile().tasks[0].kind
  await twice(a, button(tasks, '更换任务 1'), '已更换任务')
  const after = a.profile()
  assert.equal(after.money, 150400)
  assert.notEqual(after.tasks[0].kind, previous)
  assert.equal(new Set(after.tasks.map(t => t.kind)).size, 3)
  const book = await page(a, button(await page(a, '/cv', '战术终端'), '收藏室'), '收藏室')
  assert(!Array.isArray(book.body))
  assert(JSON.stringify(book.body).includes('未收录 · 古董怀表'))
  assert(JSON.stringify(book.body).includes('100% · ◈2000000'))
  await a.ask('queue proving NORMAL', '已加入匹配')
  await a.ask('season claim 2', '请回到大厅')
  await a.ask('cancel', '已取消匹配')
  await stop()
  await start()
  const back = await login('a')
  assert.deepEqual(back.profile(), after)
  await back.ask('season claim 1', '已经领取过')
  reminders(back)
  console.log('PASS terminal buttons, stale/foreign clicks, reroll and money/item claim replay, queue exclusion, restart')
}

async function failedClaim () {
  const bot = await login('f')
  // This acknowledged write also puts the login migration behind us in the writer FIFO.
  // The success message and the redrawn dialog may arrive in separate packets. Opening a
  // second page here could invalidate the first token before we send the failing click.
  const season = await page(bot, '/cv season claim 1', '赛季通行证')
  await bot.expect('已领取通行证第 1 级')
  const before = fs.readFileSync(file('f'))
  const token = button(season, '领取第 3 级')
  const journal = file('f') + '.unsaved'
  fs.writeFileSync(journal, 'private test only', { flag: 'wx' })
  bot.chat(token)
  await wait(() => !clients.has(bot), 'failed claim disconnect')
  assert.match(bot.failure?.message, /档案读写失败/)
  assert(!bot.lines.some(line => line.includes('已领取通行证第 3 级')))
  assert.deepEqual(fs.readFileSync(file('f')), before)
  fs.unlinkSync(journal)
  // Restoring the filesystem cannot clear the writer's failed UUID in this process.
  await assert.rejects(login('f'), /档案读写失败/)
  assert.match(server.log, /Unsaved profile:/)
  assert.deepEqual(fs.readFileSync(file('f')), before)
  await stop()
  await start()
  const back = await login('f')
  assert.deepEqual(back.profile(), JSON.parse(before))
  back.chat(token)
  await back.ask('status', '大厅')
  assert.deepEqual(back.profile().seasonClaimed, [1])
  await twice(back, '/cv season claim 3', '已领取通行证第 3 级')
  assert.deepEqual(back.profile().seasonClaimed, [1, 3])
  assert.deepEqual(back.profile().mailbox.map(i => [i.id, i.amount]), [['medkit_s', 1], ['medkit_s', 1]])
  console.log('PASS failed claim kicked, same-process reload refused after repair, restart restored last commit and granted once')
}

async function deploy (bot, map = 'proving') {
  await bot.ask(`queue ${map} NORMAL`, `· ${map} · 小队`)
  assert(bot.profile().activeRaid)
}

async function failedSettlement () {
  const bot = await login('i')
  await deploy(bot)
  const journal = file('i') + '.unsaved'
  const before = fs.readFileSync(file('i'))
  fs.writeFileSync(journal, 'private test only', { flag: 'wx' })
  bot.chat('/cv leave confirm')
  await wait(() => !clients.has(bot), 'failed settlement disconnect')
  assert.match(bot.failure?.message, /档案读写失败/)
  reminders(bot)
  assert.deepEqual(fs.readFileSync(file('i')), before)
  fs.unlinkSync(journal)
  await stop()
  await start()
  const back = await login('i')
  await back.ask('season claim 4', '尚未解锁')
  assert.equal(back.profile().seasonXp, 3990)
  reminders(back)
  console.log('PASS failed settlement and restart never announced a provisional tier')
}

async function startSearch (bot, x) {
  const hit = await wait(() => Object.values(bot.entities).find(e => e.name === 'interaction' &&
    Math.hypot(e.position.x - x, e.position.z - 13.5) < 0.1), 'interaction entity')
  await bot.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
}

async function search (bot, x) {
  const title = x === 6.5 ? '测试军械库 · 医疗' : '杂物箱'
  const previous = bot.currentWindow
  const mark = bot.lines.length
  await startSearch(bot, x)
  const page = await wait(() => {
    if (bot.failure) throw bot.failure
    const current = bot.currentWindow
    if (current && current !== previous && bot.opened.has(current)) {
      return rewardsWindow(current, title, packed, modelPack.text)
    }
    // The interrupted search already started revealing this roll. Nothing has
    // been taken, so neither of the two reopens may silently become an empty crate.
    assert(!bot.lines.slice(mark).includes('箱子已空。'), 'Unexpected empty reward fixture')
  }, 'complete search of ' + title)
  bot.closeWindow(page)
}

async function interruptSearch (bot) {
  let started = false
  const observe = packet => { if (JSON.stringify(packet.text).includes('搜索中')) started = true }
  bot._client.on('action_bar', observe)
  try {
    await startSearch(bot, 10.5)
    await wait(() => started, 'search clock before first display', 3000)
    const menu = await page(bot, '/cv', '行动终端') // Cancels the clock after rolling the shared list.
    for (const label of ['生命状态', '安全箱', '释放技能', '撤离点情报', '行动背包']) button(menu, label)
    const tasks = await page(bot, button(menu, '每日任务'), '每日任务')
    assert(!bot.currentWindow)
    assert(JSON.stringify(tasks.body).includes('1/2'))
    bot.chat(tasks.exit_action.action.command)
  } finally { bot._client.off('action_bar', observe) }
}

async function extract (bot) {
  const mark = bot.lines.length
  const { x, z } = bot.entity.position
  await bot.look(Math.atan2(x - 8.5, z - 8.5), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - 8.5, bot.entity.position.z - 8.5) < 1.2, 'walk to exit')
  } finally { bot.clearControlStates() }
  await bot.expect('行动结算', mark)
  assert.equal(bot.profile().activeRaid ?? null, null)
}

async function extraction () {
  const bot = await login('c')
  await deploy(bot)
  await bot.ask('season claim 1', '请回到大厅')
  await search(bot, 6.5)
  await search(bot, 6.5)
  const current = await page(bot, '/cv tasks', '每日任务')
  assert(JSON.stringify(current.body).includes('1/2'))
  bot.chat(current.exit_action.action.command)
  await interruptSearch(bot)
  await search(bot, 10.5)
  await bot.expect('每日任务完成')
  await search(bot, 10.5)
  assert.equal(bot.lines.filter(line => line.includes('每日任务完成')).length, 1)
  reminders(bot)
  console.log('PASS pre-rolled timed search cancelled at 1/2, credited at first display, repeat ignored')
  await extract(bot)
  const saved = bot.profile()
  assert.equal(saved.stats.tasks_done, 2)
  assert(saved.tasks.every(t => t.done))
  assert.equal(saved.money, 150000 + 1800 + 7000 + 20000 + 100000 + 20000)
  assert.equal(saved.tutorialMask, 63)
  assert.equal(saved.tutorialDone, true)
  assert.equal(saved.xp, 345 + 475 + 150)
  assert.equal(saved.seasonXp, saved.xp + 3990)
  reminders(bot, [4, 1])
  assert.equal(saved.collected.length, 4)
  assert.deepEqual(saved.collectionRewards, [25])
  const collection = await page(bot, '/cv collection', '收藏室')
  assert(JSON.stringify(collection.body).includes('怀表'))
  await deploy(bot)
  await extract(bot)
  assert.equal(bot.profile().money, saved.money)
  assert.equal(bot.profile().stats.tasks_done, 2)
  assert.deepEqual(bot.profile().collectionRewards, [25])
  assert.equal(bot.lines.filter(line => line.includes('新手指引完成')).length, 1)
  assert.equal(bot.lines.filter(line => line.includes('今日任务全部完成')).length, 1)
  reminders(bot, [4, 1], [5, 1])
  for (const other of clients) if (other !== bot) reminders(other)
  bot.quit()
  await wait(() => !clients.has(bot), 'season logout')
  const back = await login('c')
  await twice(back, '/cv season claim 4', '已领取通行证第 4 级')
  await back.ask('season claim 4', '已经领取过')
  reminders(back)
  assert.deepEqual(back.profile().seasonClaimed, [4])
  console.log('PASS private season messages and chimes once per commit, no replay on login or claim')
  console.log('PASS guide, first search, extraction, all-done bonus and collection milestone once across two raids')
}

async function surrender () {
  const bot = await login('g')
  await deploy(bot)
  const raid = bot.profile().activeRaid
  const tasks = await page(bot, button(await page(bot, '/cv', '行动终端'), '每日任务'), '每日任务')
  const swap = button(tasks, '更换任务 1')
  bot.chat(swap)
  bot.chat(swap)
  await bot.expect('已更换任务')
  await wait(() => bot.dialogs.at(-1) !== tasks, 'refreshed tasks')
  const menu = await page(bot, '/cv', '行动终端')
  const warning = await page(bot, button(menu, '放弃行动'), '放弃行动？')
  assert(JSON.stringify(warning.body).includes('安全箱'))
  const stale = button(warning, '确认放弃')
  const returned = await page(bot, warning.exit_action.action.command, '行动终端')
  bot.chat(stale)
  const second = await page(bot, button(returned, '放弃行动'), '放弃行动？')
  assert.equal(bot.profile().activeRaid, raid)
  const confirm = button(second, '确认放弃')
  assert.notEqual(confirm, stale)
  await twice(bot, confirm, '行动结算')
  assert.equal(bot.profile().activeRaid ?? null, null)
  assert.deepEqual(bot.profile().secure.map(i => [i.id, i.amount]), [['pocket_watch', 1]])
  assert(!JSON.stringify(bot.profile().loadout).includes('gold_bar'))
  assert.equal(bot.profile().money, 147000)
  reminders(bot, [4, 1])
  await deploy(bot)
  bot.chat(swap)
  bot.chat(confirm)
  const next = await page(bot, '/cv', '行动终端')
  button(next, '放弃行动')
  await extract(bot)
  assert.equal(bot.lines.filter(line => line.includes('已更换任务')).length, 1)
  assert.equal(bot.lines.filter(line => line.includes('行动结算')).length, 2)
  reminders(bot, [4, 1])
  console.log('PASS surrender warning, return, stale and repeated confirmation, secure cargo and next raid')
}

async function interrupt (crash) {
  const bot = await login('d')
  const before = bot.profile()
  await deploy(bot)
  await search(bot, 6.5)
  await bot.expect('每日任务完成')
  await bot.ask('rank', '账号 Lv.2')
  const dialog = await page(bot, '/cv tasks', '每日任务')
  const swap = button(dialog, '更换任务 2')
  bot.chat(swap)
  bot.chat(swap)
  await bot.expect('已更换任务')
  reminders(bot)
  await stop(crash)
  await start()
  const back = await login('d')
  const saved = back.profile()
  for (const field of ['money', 'level', 'xp', 'seasonXp', 'seasonClaimed', 'collectionRewards', 'collected', 'stats', 'tasks', 'taskDay', 'loadout', 'secure', 'reports']) {
    assert.deepEqual(saved[field], before[field], `voided ${field}`)
  }
  assert.equal(saved.activeRaid ?? null, null)
  assert.equal(saved.mail.length, before.mail.length + 1)
  assert.equal(saved.mail.at(-1).money, 5000)
  reminders(back)
  console.log('PASS task, level reward, pass progress and swap fee rolled back on', crash ? 'SIGKILL' : 'stop')
  await stop()
}

async function exportedRaid () {
  // Keep the exported terrain, goal and duration. Move only the test spawn to the guaranteed exit.
  execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import sys, yaml, shutil
src = Path(sys.argv[1]); out = Path('exported'); (out / 'maps').mkdir(parents=True)
data = yaml.safe_load((src / 'maps/rustport.yml').read_text())
for name in ('craftov_lobby', data['template']):
    shutil.copytree(src / 'templates' / name, out / 'templates' / name)
point = next(p for p in data['extracts'] if p['type']=='ALWAYS' and p.get('chance', 1)==1)
data['spawns'] = [dict(group=1,x=point['x'],y=point['y'],z=point['z'])]
(out / 'maps/rustport.yml').write_text(yaml.safe_dump(data, allow_unicode=True))
`, path.join(root, 'build/world-content')], { cwd })
  await start(true)
  const bot = await login('e')
  const dialog = await page(bot, '/cv tasks', '每日任务')
  assert(JSON.stringify(dialog.body).includes('锈港'))
  await deploy(bot, 'rustport')
  await bot.expect('行动结算')
  assert.equal(bot.profile().tasks[0].done, true)
  assert.equal(bot.profile().money, 162000 + 7000)
  assert.equal(bot.profile().seasonXp, 3990 + 600 + 475 + 150)
  reminders(bot, [5, 2])
  console.log('PASS exported rustport map and extraction contracts, two tiers in one reminder')
  await stop()
}

async function run () {
  console.log('Reward regression', packed ? 'simulated loaded pack' : 'vanilla fallback', `127.0.0.1:${port}`)
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'craftov-rewards-'))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  seed('a'); seed('b'); seed('f')
  seed('i', { seasonXp: 3990, briefed: true })
  seed('g', { seasonXp: 3990, briefed: true, secure: [{ id: 'pocket_watch', amount: 1 }] })
  seed('c', { seasonXp: 3990, tutorialMask: 39, briefed: true, tasks: [task('SEARCH', 2, 1800), task('EXTRACT', 1, 7000), task('PLAYER_KILL', 1, 16000, { done: true, progress: 1 })],
    collected: ['gold_crown', 'star_crystal', 'gramophone'], secure: [{ id: 'pocket_watch', amount: 1 }] })
  seed('d', { seasonXp: 3990, level: 1, xp: 799, tasks: [task('SEARCH', 1, 900), task('EXTRACT', 1, 7000), task('PLAYER_KILL', 2, 32000)] })
  seed('e', { seasonXp: 3990, tasks: [task('EXTRACT_MAP', 1, 12000, { map: 'rustport', mapName: '锈港' }), task('EXTRACT', 1, 7000), task('PLAYER_KILL', 2, 32000)] })
  seed('h', { briefed: true, money: 127, stats: { tasks_done: 1 }, tasks: [
    task('HEADSHOT', 3, 9000, { done: true, progress: 3 }), task('MELEE_KILL', 2, 18000, { progress: 1 }),
    task('SEARCH', 8, 7200, { progress: 6 })
  ] })
  await start()
  await importedDailies()
  await start()
  await terminal()
  await failedClaim()
  await failedSettlement()
  await extraction()
  await surrender()
  await interrupt(false)
  await start()
  await interrupt(true)
  await exportedRaid()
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
