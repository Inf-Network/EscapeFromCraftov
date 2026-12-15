// Run with the installed distribution and local map templates. No external server is used.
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
const accepting = process.argv[2] === '--queue-accept'
const succession = process.argv[2] === '--succession'
const numbered = process.argv[2] === '--numbers'
const settled = numbered || succession || process.argv[2] === '--settled'
const port = Number(process.env.PORT || (accepting ? 27101 : numbered ? 27057 : succession ? 27051 : settled ? 26855 : 26293))
assert([26293, 26464, 26855, 26857, 27051, 27052, 27053, 27057, 27101, 27103, 27104, 27105, 27106].includes(port), 'Use an isolated party test port')
const prefix = 'p' + randomBytes(6).toString('hex')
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
  assert(!server || server.closed)
  assert.deepEqual(listener(), [])
  const child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: accepting ? '9' : '4', CRAFTOV_RECONNECT_SECONDS: numbered ? '14' : succession ? '90' : settled ? '30' : '5',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: settled || accepting ? 'content' : path.join(root, 'build/world-content')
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
  assert.deepEqual(listener(), [`p${child.pid}`, `n127.0.0.1:${port}`])
}

async function stop () {
  server.stopping = true
  const child = server.child
  child.stdin.write('stop\n')
  await wait(() => server.closed && !clients.size, 'shutdown', 30000)
  assert.equal(child.exitCode, 0)
  assert.deepEqual(listener(), [])
}

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(prefix + suffix) + '.json')
}

async function login (suffix) {
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  bot.lines = []
  bot.bars = []
  if (accepting) bot._client.on('action_bar', packet => bot.bars.push(JSON.stringify(nbt.simplify(packet.text))))
  bot.dialogs = []
  bot.links = []
  bot._client.on('system_chat', packet => {
    if (packet.isActionBar) return
    const message = nbt.simplify(packet.content)
    for (const part of message.extra || []) {
      if (part.text === '[接受]' && part.click_event?.action === 'run_command') bot.links.push(part.click_event.command)
    }
  })
  bot._client.on('show_dialog', packet => bot.dialogs.push(nbt.simplify(packet.dialog.data)))
  bot._client.on('window_items', packet => {
    if (packet.windowId === bot.currentWindow?.id) bot.currentWindow.revision = packet.stateId
  })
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
    bot.chat(cmd)
    return bot.expect(text, from)
  }
  bot.profile = () => JSON.parse(fs.readFileSync(file(suffix), 'utf8'))
  await bot.expect('独立测试档案')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

function button (dialog, label) {
  const action = dialog.actions?.find(a => a.label === label)
  assert(action, `Missing ${label}: ${JSON.stringify(dialog.actions)}`)
  return action.action.command
}

const body = dialog => JSON.stringify(dialog.body)
async function page (bot, cmd, title = '我的小队') {
  const index = bot.dialogs.length
  bot.chat(cmd)
  const dialog = await wait(() => {
    if (bot.failure) throw bot.failure
    return bot.dialogs.length > index && bot.dialogs.at(-1)
  }, `${cmd} opens ${title}`)
  assert(dialog.title.text.includes(title), JSON.stringify(dialog.title))
  if (dialog.title.text.includes('我的小队')) {
    const rows = Array.isArray(dialog.body) ? dialog.body : [dialog.body]
    assert(rows.length > 0 && rows.every(row => row.width <= 300))
    const cols = dialog.columns || 2
    assert(cols * Math.max(...dialog.actions.map(a => a.width)) + (cols - 1) * 10 <= 300)
  }
  return dialog
}

async function invite (leader, target, command) {
  const previous = target.links.length
  const mark = target.lines.length
  await leader.ask(command, '已发出邀请')
  await target.expect(leader.username + ' 邀请你加入小队', mark)
  assert.equal(target.links.length, previous + 1)
  const link = target.links.at(-1)
  assert.match(link, /^\/cv party accept [0-9a-f-]{36}$/)
  return link
}

async function exercise (a, b, c, d) {
  const main = await page(a, '/cv', '战术终端')
  const solo = await page(a, button(main, '小队'))
  assert(body(solo).includes('1 · ' + b.username), body(solo))
  const token = button(solo, '邀请 1')
  c.chat(token)
  await c.ask('/cv status', '大厅')
  assert.equal(b.links.length, 0)
  const first = await invite(a, b, token)
  a.chat(token)
  await a.ask('/cv status', '大厅')
  assert.equal(b.links.length, 1)
  const pending = await page(b, '/squad')
  assert(body(pending).includes(a.username) && body(pending).includes('剩余'))
  const replaced = await invite(c, b, `/squad invite ${b.username}`)
  await d.ask(replaced, '没有有效邀请')
  const update = await page(b, button(pending, '接受邀请'))
  assert(body(update).includes(c.username + ' 邀请你加入小队'))
  await b.ask(first, '没有有效邀请')
  const preview = await page(a, '/cv deploy', '部署行动')
  const current = await invite(a, b, `/party invite ${b.username}`)
  const accepted = await page(b, button(await page(b, '/cv party'), '接受邀请'), '2/3')
  assert(body(accepted).includes('队长 · ' + a.username))
  assert(!accepted.actions.some(x => x.label.includes('移除') || x.label.includes('邀请')))
  await b.ask(current, '没有有效邀请')
  await b.ask(`/party invite ${d.username}`, '只有队长')
  await b.ask('/cv queue proving NORMAL', '只有队长')
  const changed = await page(a, button(preview, '开始匹配'), '部署行动')
  assert(body(changed).includes('小队已变化') && body(changed).includes(b.username))
  await a.ask('/cv status', '大厅')
  console.log('PASS terminal, numbered invite, stale and foreign clicks, replaced invitation and menu acceptance')

  const chatLink = await invite(a, c, `/cv party invite ${c.username}`)
  const old = await page(a, '/party', '2/3')
  await c.ask(chatLink, '已加入小队')
  const full = await page(a, button(old, '移除队员 1'), '3/3')
  assert(body(full).includes('小队已变化'))
  assert(body(full).includes('小队已满') && body(full).includes(c.username))
  assert(!full.actions.some(x => x.label.startsWith('邀请 ')))
  const left = await page(a, button(full, '移除队员 2'), '2/3')
  await c.expect('已被移出小队')
  assert(body(left).includes('队员 1 · ' + b.username))
  console.log('PASS chat acceptance, stale removal refused, three-person cap and correct kick target')

  const deferred = await invite(a, d, `/cv party invite ${d.username}`)
  const before = await page(b, '/cv party')
  const mark = b.lines.length
  await a.ask('/cv queue proving NORMAL', '已加入匹配')
  await b.expect('已加入匹配', mark)
  b.chat(button(before, '离开小队'))
  await b.ask('/cv status', '匹配中')
  const locked = await page(a, '/cv party')
  assert.deepEqual(locked.actions.map(x => x.label), ['刷新'])
  await a.ask(`/party kick ${b.username}`, '不能改动小队')
  await d.ask(deferred, '无法加入')
  await Promise.all([a.expect('· proving · 小队'), b.expect('· proving · 小队')])
  assert(a.profile().activeRaid)
  assert.equal(a.profile().activeRaid, b.profile().activeRaid)
  assert(!d.profile().activeRaid)
  await b.ask('/party leave', '请先离开匹配或行动')
  await d.ask('/cv party accept', '无法加入')
  await a.ask('/cv leave confirm', '已放弃本次行动')
  await b.ask('/cv leave confirm', '已放弃本次行动')
  await wait(() => !a.profile().activeRaid && !b.profile().activeRaid, 'return to lobby')
  await sleep(350)
  console.log('PASS queued menu is read-only, stale leave ignored, fixed deployment roster and no late joins')

  await invite(a, c, `/party invite ${c.username}`)
  await c.ask('/party accept', '已加入小队')
  const quit = await page(a, '/cv party', '3/3')
  const alone = await page(a, button(quit, '离开小队'), '1/3')
  await page(a, alone.exit_action.action.command, '战术终端')
  const promoted = await page(b, '/squad', '2/3')
  assert(body(promoted).includes('队长 · ' + b.username))
  await b.ask(`/squad kick ${c.username}`, '已移出队员')
  await page(c, '/party', '1/3')
  console.log('PASS plain commands, menu leave, leader succession, squad alias and back to terminal')
}

async function reconnect (bot) {
  bot.quit()
  await wait(() => !clients.has(bot), 'previous connection closed')
  const next = await login(bot.username.slice(prefix.length))
  assert.equal(next._client.uuid, bot._client.uuid)
  return next
}

async function roster (viewer, ...players) {
  const menu = await page(viewer, '/party', `${players.length}/3`)
  players.forEach((player, i) => {
    const label = (i ? `队员 ${i}` : '队长') + ' · ' + player.username
    assert(body(menu).includes(label), `missing ${label} in ${body(menu)}`)
  })
  return menu
}

async function recheck (a, b, c, d) {
  const send = (from, to) => invite(from, to, `/party invite ${to.username}`)
  const preview = () => page(a, '/cv deploy', '部署行动')
  const reconfirm = async (previous, ...players) => {
    const next = await page(a, button(previous, '开始匹配'), '部署行动')
    assert(body(next).includes('小队已变化'), body(next))
    for (const player of players) assert(body(next).includes(player.username))
    assert.notEqual(button(previous, '开始匹配'), button(next, '开始匹配'))
    return next
  }

  const solo = await preview()
  const incoming = await send(d, a)
  const first = await send(a, b)
  const staleMenu = await page(b, '/party')
  const other = await send(c, b)
  const latest = await send(a, b)
  const refreshed = await page(b, button(staleMenu, '接受邀请'), '1/3')
  assert(body(refreshed).includes(a.username + ' 邀请你加入小队'))
  await b.ask(first, '没有有效邀请')
  await b.ask(other, '没有有效邀请')
  await b.ask(latest, '已加入小队')
  const stale = await send(a, c)
  await b.ask('/party leave', '已离开小队')
  await c.ask(stale, '小队已变化')
  await reconfirm(solo, a)
  await a.ask(incoming, '没有有效邀请')
  await a.ask('/cv status', '大厅')
  console.log('PASS alternating leaders, replacement token survives stale clicks, solo roster restored but preview expired')

  await b.ask(await send(a, b), '已加入小队')
  const duo = await preview()
  const pending = await send(a, c)
  const oldPage = await page(c, '/party')
  await b.ask('/party leave', '已离开小队')
  await b.ask(await send(a, b), '已加入小队')
  const noInvite = await page(c, button(oldPage, '接受邀请'), '1/3')
  assert(!noInvite.actions.some(action => action.label === '接受邀请'))
  await c.ask(pending, '没有有效邀请')
  await reconfirm(duo, a, b)
  await a.ask('/cv status', '大厅')
  await roster(b, a, b)
  console.log('PASS identical ordered roster after leave and rejoin invalidates invite and deploy actions')

  const attempts = []
  for (const player of [c, d]) attempts.push({ player, link: await send(a, player), mark: player.lines.length })
  for (const { player, link } of attempts) player.chat(link)
  const joined = ({ player, mark }) => player.lines.slice(mark).some(line => line.includes('已加入小队'))
  await wait(() => attempts.every(attempt => joined(attempt) || attempt.player.lines.slice(attempt.mark)
    .some(line => line.includes('无法加入该小队'))), 'last seat replies')
  assert.equal(attempts.filter(joined).length, 1)
  const winner = attempts.find(joined).player
  const loser = attempts.find(x => !joined(x))
  await roster(b, a, b, winner)
  await winner.ask('/party leave', '已离开小队')
  await loser.player.ask(loser.link, '没有有效邀请')
  await loser.player.ask('/party accept', '没有有效邀请')
  await roster(a, a, b)
  await loser.player.ask(await send(a, loser.player), '已加入小队')
  await roster(a, a, b, loser.player)
  await loser.player.ask('/party leave', '已离开小队')
  console.log('PASS two simultaneous accepts, exactly one winner, vacated seat requires a new invite')

  await b.ask('/party leave', '已离开小队')
  const abandoned = await send(a, b)
  await a.ask(await send(d, a), '已加入小队')
  await d.ask('/party leave', '已离开小队')
  await b.ask(abandoned, '没有有效邀请')
  await roster(a, a)
  const beforeTarget = await send(a, b)
  const oldCandidate = button(await roster(a, a), '邀请 1')
  b = await reconnect(b)
  await b.ask(beforeTarget, '没有有效邀请')
  const refresh = await page(a, oldCandidate, '1/3')
  assert(body(refresh).includes('请选择其他在线玩家'))
  assert.equal(b.links.length, 0)
  const beforeLeader = await send(a, b)
  a = await reconnect(a)
  await b.ask(beforeLeader, '没有有效邀请')
  await b.ask(await send(a, b), '已加入小队')
  const previous = await preview()
  const mark = a.lines.length
  b = await reconnect(b)
  await a.expect('当前小队人数 1/3', mark)
  await b.ask(await send(a, b), '已加入小队')
  const confirmed = await reconfirm(previous, a, b)
  await a.ask(button(confirmed, '开始匹配'), '已加入匹配')
  await b.ask('/cv cancel', '已取消匹配')
  await roster(a, a, b)
  console.log('PASS leader changes team, reconnect on either end, old candidate, fresh roster confirmation and queue cancellation')

  const chest = previous => wait(() => {
    const w = a.currentWindow
    return w && w !== previous && Number.isInteger(w.revision) && w
  }, 'deployment chest')
  const submit = w => a._client.write('window_click', { windowId: w.id, stateId: w.revision,
    slot: 40, mouseButton: 0, mode: 0, changedSlots: [], cursorItem: null })
  a.chat('/cv deploy chest')
  const original = await chest()
  await b.ask('/party leave', '已离开小队')
  await c.ask(await send(a, c), '已加入小队')
  submit(original)
  const replacement = await chest(original)
  const names = JSON.stringify(replacement.slots[38].components)
  assert(names.includes('小队已变化') && names.includes(c.username) && !names.includes(b.username), names)
  await c.ask('/party leave', '已离开小队')
  await c.ask(await send(a, c), '已加入小队')
  submit(replacement)
  const rebuilt = await chest(replacement)
  assert(JSON.stringify(rebuilt.slots[38].components).includes('小队已变化'))
  await c.ask('/cv status', '大厅')
  const signupMark = a.lines.length
  submit(rebuilt)
  await a.expect('已加入匹配', signupMark)
  await c.ask('/cv cancel', '已取消匹配')
  await b.ask('/cv status', '大厅')
  console.log('PASS chest same-size substitution and identical rejoin both require a fresh confirmation')
  await c.ask('/party leave', '已离开小队')
  await escortChecks(a, b, c, d, send)
  await parallelInvites(a, b, c, d, send)
}

async function escortChecks (a, b, c, d, send) {
  const hall = bot => page(bot, '/cv escort', '护航大厅')
  const before = a.profile().money
  const posted = await page(a, '/cv escort create 20000', '护航大厅')
  const id = posted.actions.find(x => x.label.startsWith('取消 #')).label.split('#')[1]
  const accept = async bot => button(await hall(bot), '接取 #' + id)
  const old = await accept(c)
  await a.ask(await send(b, a), '已加入小队')
  const mark = c.lines.length
  c.chat(old)
  await wait(() => c.lines.slice(mark).some(line => /已接取|小队已变化/.test(line)), 'stale escort result')
  assert(!c.lines.slice(mark).some(line => line.includes('已接取')), 'old escort button added C to B/A')
  await roster(c, c)
  await roster(b, b, a)
  await c.ask('/cv escort accept ' + id, '委托人不是队长')
  assert(!(await hall(c)).actions.some(x => x.label === '接取 #' + id))
  assert.equal(a.profile().escortEscrow, 20000)
  await a.ask('/party leave', '已离开小队')

  const clientRestored = await accept(c)
  await b.ask(await send(a, b), '已加入小队')
  await b.ask('/party leave', '已离开小队')
  await c.ask(clientRestored, '小队已变化')
  await roster(c, c)
  const guardChanged = await accept(c)
  await d.ask(await send(c, d), '已加入小队')
  await c.ask(guardChanged, '小队已变化')
  await roster(c, c, d)
  await d.ask('/party leave', '已离开小队')
  const second = await accept(d)
  await c.ask(await accept(c), '已接取')
  await d.ask(second, '小队已变化')
  await d.ask(await accept(d), '已接取')
  await roster(a, a, c, d)
  await a.ask('/cv escort cancel', '委托已取消')
  assert.equal(a.profile().money, before)
  assert.equal(a.profile().escortEscrow, 0)
  await c.ask('/party leave', '已离开小队')
  await d.ask('/party leave', '已离开小队')
  console.log('PASS stale client and guard rosters, non-leader command refused, fresh two-guard acceptance and refund')
}

async function parallelInvites (a, b, c, d, send) {
  const first = await send(a, b)
  await send(a, c)
  const remaining = button(await page(c, '/party'), '接受邀请')
  const spare = await send(a, d)
  await b.ask(first, '已加入小队')
  await page(c, remaining, '3/3')
  await roster(a, a, b, c)
  await b.ask('/party leave', '已离开小队')
  await d.ask(spare, '小队已变化')
  await c.ask('/party leave', '已离开小队')
  const early = await send(a, b)
  await c.ask(await send(a, c), '已加入小队')
  await b.ask(early, '已加入小队')
  await roster(a, a, c, b)
  console.log('PASS parallel invites in both acceptance orders, original menu and chat links, no revival after full')
}

// Two independent pools on the exported terrain, with an exit five blocks from spawn.
function settledMaps () {
  execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import sys, yaml
src = Path(sys.argv[1]); dest = Path('content'); (dest / 'maps').mkdir(parents=True)
(dest / 'templates').symlink_to(src / 'templates', target_is_directory=True)
data = yaml.safe_load((src / 'maps/proving.yml').read_text())
point = next(e for e in data['extracts'] if e['type'] == 'ALWAYS')
point.update(x=106.5, y=65, z=8.5, seconds=1, radius=1.5, chance=1)
data.update(test=False, spawns=[dict(group=g, x=106.5, y=65, z=13.5) for g in (1, 2)],
            extracts=[point], ai=[], bosses=[], switches=[], containers=[])
for key in ['first', 'second']:
    (dest / 'maps' / (key + '.yml')).write_text(yaml.safe_dump(dict(data, id=key, name=key)))
`, path.join(root, 'build/world-content')], { cwd })
}

async function extract (bot) {
  const mark = bot.lines.length
  const { x, z } = bot.entity.position
  await bot.look(Math.atan2(x - 106.5, z - 8.5), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - 106.5, bot.entity.position.z - 8.5) < 1.2, 'walk to exit')
  } finally { bot.clearControlStates() }
  await bot.expect('行动结算', mark)
  await bot.ask('/cv status', '大厅')
  const saved = bot.profile()
  assert(!saved.activeRaid && !saved.deployment)
  assert(saved.reports[0].outcome.includes('撤离成功'))
}

async function settledParty (a, b, c) {
  const posted = await page(a, '/cv escort create 50000', '护航大厅')
  const id = posted.actions.find(x => x.label.startsWith('取消 #')).label.split('#')[1]
  for (const guard of [b, c]) await guard.ask('/cv escort accept ' + id, '已接取')
  const before = await roster(b, a, b, c)
  await a.ask('/cv queue first NORMAL', '已加入匹配')
  b.chat(button(before, '离开小队'))
  await b.ask('/party leave', '请先离开匹配或行动')
  await b.ask('/cv status', '匹配中')
  const entries = await Promise.all([a, b, c].map(p => p.expect('· first · 小队')))
  assert.equal(new Set(entries).size, 1)
  const raid = a.profile().activeRaid
  assert(raid && [b, c].every(p => p.profile().activeRaid === raid))
  await b.ask('/cv party leave', '请先离开匹配或行动')
  await extract(b)
  assert([a, c].every(p => p.profile().activeRaid === raid))
  const returned = await roster(b, a, b, c)
  assert.deepEqual(returned.actions.map(x => x.label), ['离开小队', '刷新'])
  const leave = button(returned, '离开小队')
  const start = b.lines.length
  await page(b, leave, '1/3')
  b.chat(leave)
  await b.ask('/cv escort create 20000', '老板这局结束后')
  assert.equal(b.lines.slice(start).filter(line => line.includes('你已离开小队')).length, 1)
  const solo = await b.ask('/cv queue second NORMAL solo', '· second · 小队')
  const next = b.profile().activeRaid
  assert(next && next !== raid)
  assert.equal(b.profile().reports.length, 1)
  console.log('PASS queue and raid locked, extracted guard leaves by button and enters another map')

  // The clients left in the original squad still share its private channel.
  const text = 'check' + randomBytes(5).toString('hex')
  a.chat(text)
  await c.expect(text)
  await c.ask('/squad leave', '请先离开匹配或行动')
  await extract(a)
  await wait(() => [b, c].every(p => p.profile().stats.escort_income === 25000), 'frozen escort shares')
  assert.equal(a.profile().escortEscrow, 0)
  assert.equal(a.profile().money, 100000)
  assert.equal(b.profile().activeRaid, next)
  assert.equal(c.profile().activeRaid, raid)
  assert(!b.lines.some(line => line.includes(text)))
  assert.equal(await b.ask('/cv status', '· second · 小队'), solo.split(' · /cv exits')[0])
  console.log('PASS original squad chat isolated and both original guards paid exactly once across maps')

  const mark = a.lines.length
  c.quit()
  await wait(() => !clients.has(c), 'teammate disconnected')
  let leader = await page(a, '/party', '2/3')
  if (!body(leader).includes('离线队员')) leader = await page(a, button(leader, '刷新'), '2/3')
  assert(body(leader).includes('离线队员'))
  assert.deepEqual(leader.actions.map(x => x.label), ['移出离线 1', '离开小队', '刷新'])
  await a.ask('/party kick ' + c.username, '不能改动小队')
  await a.ask('/party leave', '已离开小队')
  await roster(a, a)
  assert.equal(a.lines.slice(mark).filter(line => line.includes('你已离开小队')).length, 1)
  c = await login('c')
  assert.equal(await c.expect('· first · 小队'), entries[2])
  assert.equal(c.profile().activeRaid, raid)
  await Promise.all([b, c].map(extract))
  assert.deepEqual(b.profile().reports.map(r => r.map), ['second', 'first'])
  for (const guard of [b, c]) {
    assert.equal(guard.profile().stats.escort_income, 25000)
    assert.equal(guard.profile().money, 175000)
  }
  for (const bot of [a, c]) assert.equal(bot.profile().reports.length, 1)
  console.log('PASS settled leader leaves by command, offline teammate rejoins original raid, receipts and balances intact')
}

async function successionParty (a, b, c) {
  const issued = await page(a, '/cv escort create 50000', '护航大厅')
  const id = issued.actions.find(x => x.label.startsWith('取消 #')).label.split('#')[1]
  for (const p of [b, c]) await p.ask('/cv escort accept ' + id, '已接取')
  await a.ask('/cv queue first NORMAL', '已加入匹配')
  const entries = await Promise.all([a, b, c].map(p => p.expect('· first · 小队')))
  const raid = a.profile().activeRaid
  assert(raid && [b, c].every(p => p.profile().activeRaid === raid))
  async function away () {
    a.quit()
    await wait(() => !clients.has(a), 'original leader quits')
    await sleep(250)
  }
  await away()
  await b.ask('/party lead', '仅空闲大厅队员')
  await extract(b)
  await extract(c)
  const stale = button(await page(b, '/squad'), '接任队长')
  a = await login('a')
  assert.equal(await a.expect('· first · 小队'), entries[0])
  const online = await page(b, stale)
  assert(body(online).includes('队长 · ' + a.username))
  assert(!online.actions.some(x => x.label === '接任队长'))
  await away()
  const one = await page(b, '/party')
  const two = await page(c, '/party')
  const lead = button(one, '接任队长')
  const promoted = await page(b, lead)
  b.chat(lead)
  const remove = button(promoted, '移出离线 1')
  assert(body(promoted).includes('队长 · ' + b.username))
  const changed = await page(c, button(two, '接任队长'))
  assert(body(changed).includes('小队已变化') && body(changed).includes('队长 · ' + b.username))
  await c.ask('/squad kick #1', '仅大厅队长')
  await b.ask('/cv queue second NORMAL', '未就绪 1 人')
  await b.ask('/cv escort create 20000', '老板这局结束后')
  assert.equal(a.profile().escortEscrow, 50000)
  const after = await page(b, '/party')
  b.chat(remove)
  const kick = button(after, '移出离线 1')
  const duo = await page(b, kick, '2/3')
  b.chat(kick)
  assert(body(duo).includes('队员 1 · ' + c.username))
  await roster(b, b, c)
  assert.equal(b.lines.filter(line => line.includes('已接任队长')).length, 1)
  assert.equal(b.lines.filter(line => line.includes('已移出离线队员')).length, 1)
  assert.equal(a.profile().activeRaid, raid)
  assert.equal(a.profile().escortEscrow, 50000)
  console.log('PASS live seat and rejoin veto, stale and competing clicks, promotion alone does not remove the leader')
  await b.ask('/cv queue second NORMAL', '已加入匹配')
  for (const guard of [b, c]) await guard.expect('· second · 小队')
  const next = b.profile().activeRaid
  assert(next && next !== raid && c.profile().activeRaid === next)
  a = await login('a')
  assert.equal(await a.expect('· first · 小队'), entries[0])
  assert.equal(a.profile().activeRaid, raid)
  const text = 'isolated' + randomBytes(4).toString('hex')
  b.chat(text)
  await c.expect(text)
  await extract(a)
  assert(!a.lines.some(line => line.includes(text)))
  await roster(a, a)
  assert.equal(a.profile().money, 100000)
  assert.equal(a.profile().escortEscrow, 0)
  assert.equal(a.profile().reports.length, 1)
  await wait(() => [b, c].every(p => p.profile().stats.escort_income === 25000), 'original escort shares')
  for (const guard of [b, c]) {
    assert.equal(guard.profile().activeRaid, next)
    await extract(guard)
    assert.deepEqual(guard.profile().reports.map(r => r.map), ['second', 'first'])
    assert.equal(guard.profile().stats.escort_income, 25000)
    assert.equal(guard.profile().money, 175000)
  }
  await roster(c, b, c)
  console.log('PASS duo deploys separately, original lobby removal cannot revoke rejoin, original client pays both guards once')

  // Use commands for the other direction, with no contract. Keep a stale invite across the raid.
  await c.ask('/party leave', '已离开小队')
  const old = await invite(a, c, '/party invite ' + c.username)
  await b.ask(await invite(a, b, '/party invite ' + b.username), '已加入小队')
  await a.ask('/cv queue first NORMAL', '已加入匹配')
  await b.ask('/cv status', '匹配中')
  await wait(() => b.profile().activeRaid && b.profile().activeRaid === a.profile().activeRaid, 'second signup')
  await sleep(700)
  await away()
  await extract(b)
  await b.ask('/cv party lead', '已接任队长')
  await b.ask('/squad kick #1', '已移出离线队员')
  await roster(b, b)
  const fresh = await invite(b, c, '/party invite ' + c.username)
  await c.ask(old, '没有有效邀请')
  await c.ask(fresh, '已加入小队')
  await roster(c, b, c)
  console.log('PASS command takeover, numbered removal, old invitation rejected without consuming the new link')
}

async function numberedParty (a, b, c, timeout) {
  for (const mate of [b, c]) await mate.ask(await invite(a, mate, '/party invite ' + mate.username), '已加入小队')
  await a.ask('/cv queue first NORMAL', '已加入匹配')
  await Promise.all([a, b, c].map(bot => bot.expect('· first · 小队')))
  const raid = a.profile().activeRaid
  assert(raid && [b, c].every(bot => bot.profile().activeRaid === raid))
  a.quit()
  await wait(() => !clients.has(a), 'leader disconnected')
  await extract(b)
  // Stagger the deadlines so C is still waiting for a reconnect when A settles.
  if (timeout) await sleep(4500)
  c.quit()
  await wait(() => !clients.has(c), 'second absence')
  await sleep(300)
  await b.ask('/party lead', '已接任队长')
  if (timeout) {
    const shown = await page(b, '/party', '3/3')
    for (const n of [1, 2]) button(shown, '移出离线 ' + n)
    const from = b.lines.length
    await b.expect('当前小队人数 2/3', from)
    assert(!a.profile().activeRaid && a.profile().reports[0].outcome.includes('失踪'))
    assert.equal(c.profile().activeRaid, raid)
    await b.ask('/party kick #1', '编号已失效')
    assert.equal(b.lines.filter(s => s.includes('已移出离线队员')).length, 0)
    const duo = await page(b, '/party', '2/3')
    button(duo, '移出离线 1')
    console.log('PASS automatic settlement of A cannot retarget the displayed #1 to C')
  } else {
    const from = b.lines.length
    b.chat('/party kick #1')
    b.chat('/party kick #1')
    await b.expect('编号已失效', from)
    assert.equal(b.lines.slice(from).filter(s => s.includes('已移出离线队员')).length, 1)
    const duo = await page(b, '/party', '2/3')
    button(duo, '移出离线 1')
    c = await login('c')
    await c.expect('· first · 小队')
    assert.equal(c.profile().activeRaid, raid)
    c.quit()
    await wait(() => !clients.has(c), 'new absence')
    await sleep(300)
    await b.ask('/squad kick #1', '小队或连接已变化')
    const fresh = await page(b, '/party', '2/3')
    button(fresh, '移出离线 1')
    console.log('PASS duplicate #1 consumed once, second absence requires a fresh display')
  }
  await b.ask('/cv party kick #1', '已移出离线队员')
  await roster(b, b)
  assert.equal(c.profile().activeRaid, raid)
  c = await login(timeout ? 'f' : 'c')
  await c.expect('· first · 小队')
  assert.equal(c.profile().activeRaid, raid)
  await extract(c)
  if (!timeout) {
    a = await login('a')
    await a.expect('· first · 小队')
    await extract(a)
  }
  for (const bot of [a, b, c]) assert.equal(bot.profile().reports.length, 1)
  for (const bot of [...clients]) bot.quit()
  await wait(() => !clients.size, 'numbered round cleanup')
}

async function acceptWaiting (a, b, c, d) {
  const join = (bot, map = 'first') => bot.ask(`/cv queue ${map} CONFIDENTIAL trio ranked fill`, '已加入匹配')
  const send = (leader, target) => invite(leader, target, '/party invite ' + target.username)
  const unchanged = (bot, before) => {
    const p = bot.profile()
    assert(!p.activeRaid && !p.deployment)
    for (const key of ['money', 'loadout', 'secure', 'reports', 'escortEscrow']) assert.deepEqual(p[key], before[key], key)
  }
  const before = b.profile()
  await join(b)
  await wait(() => b.bars.some(s => s.includes('匹配中')), 'waiting timer')
  const first = await send(a, b)
  const panel = await page(b, '/party')
  assert(body(panel).includes('接受后取消自己的单人匹配'))
  assert.deepEqual(panel.actions.map(x => x.label), ['接受邀请', '刷新'])
  const replaced = await send(c, b)
  const newer = await page(b, button(panel, '接受邀请'))
  assert(body(newer).includes(c.username))
  await b.ask(first, '没有有效邀请')
  await join(c, 'second')
  await b.ask(replaced, '无法加入')
  for (const bot of [b, c]) await bot.ask('/cv status', '匹配中')
  unchanged(b, before)
  const last = b.bars.length
  await wait(() => b.bars.slice(last).some(s => s.includes('匹配中')), 'timer continues after refusal', 3000)
  assert(!b.bars.some(s => s.includes('已取消匹配')))
  await c.ask('/cv cancel', '已取消匹配')
  const link = button(await page(b, '/squad'), '接受邀请')
  const start = b.lines.length
  const joined = await page(b, link, '2/3')
  assert(body(joined).includes('队长 · ' + c.username))
  b.chat(link)
  await b.ask(replaced, '没有有效邀请')
  await b.ask('/cv status', '大厅')
  assert.equal(b.lines.slice(start).filter(line => line.includes('已取消自己的单人匹配')).length, 1)
  assert.equal(b.bars.filter(s => s.includes('已取消匹配')).length, 1)
  const cleared = b.bars.length
  unchanged(b, before)
  console.log('PASS waiting solo: stale link, menu replacement, busy inviter, one cancellation, unchanged fees')

  // The winner joins the existing duo. The loser must actually launch on its original ticket.
  await join(a)
  await join(d, 'second')
  const offers = await Promise.all([send(c, a), send(c, d)])
  const contenders = [a, d]
  const marks = contenders.map(bot => bot.lines.length)
  contenders.forEach((bot, index) => bot.chat(offers[index]))
  const results = await Promise.all(contenders.map((bot, i) => wait(() => bot.lines.slice(marks[i])
    .find(line => /已加入小队|无法加入|小队已变化/.test(line)), 'last seat decision')))
  assert.equal(results.filter(line => line.includes('已加入小队')).length, 1)
  const i = results.findIndex(line => line.includes('已加入小队'))
  const winner = contenders[i], loser = contenders[1 - i]
  await roster(winner, c, b, winner)
  await winner.ask('/cv status', '大厅')
  await loser.ask('/cv status', '匹配中')
  assert.equal(loser.profile().money, 150000)
  assert.equal(winner.profile().money, 150000)
  const entry = await loser.expect('行动 #', marks[1 - i])
  const active = loser.profile()
  assert(entry.includes(loser === a ? '· first ·' : '· second ·'))
  assert(active.activeRaid && active.deployment.premium > 0 && active.deployment.entryFee === 32000)
  assert.equal(active.money, 150000 - 32000 - active.deployment.premium)
  await loser.ask(offers[1 - i], '不能改动小队')
  assert.deepEqual(loser.profile().deployment, active.deployment)
  assert.equal(loser.profile().money, active.money)
  assert(!winner.profile().activeRaid && !b.profile().activeRaid)
  assert(!b.bars.slice(cleared).some(s => /匹配中|正在部署/.test(s)))
  await extract(loser)
  await winner.ask('/party leave', '已离开小队')
  await b.ask('/party leave', '已离开小队')
  console.log('PASS last seat: losing signup starts its paid raid once; old link cannot change the launch')

  const posted = await page(b, '/cv escort create 50000', '护航大厅')
  const id = posted.actions.find(x => x.label.startsWith('取消 #')).label.split('#')[1]
  const held = b.profile()
  assert.equal(held.escortEscrow, 50000)
  const stale = await send(c, b)
  await join(b)
  await b.ask('/cv cancel', '已取消匹配')
  await join(b)
  await b.ask(stale, '没有有效邀请')
  await c.ask('/cv escort accept ' + id, '请等双方小队')
  await b.ask('/cv status', '匹配中')
  unchanged(b, held)
  await send(c, b)
  await b.ask('/cv party accept', '已加入小队')
  await roster(c, c, b)
  unchanged(b, held)
  await b.ask('/cv escort cancel', '赏金已退回')
  assert.equal(b.profile().money, before.money)
  assert.equal(b.profile().escortEscrow, 0)
  console.log('PASS identical requeue invalidates the prior invitation; escort lock and escrow survive until explicit cancellation')
}

async function run () {
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/party-menu-'))
  fs.mkdirSync(path.dirname(file('a')), { recursive: true })
  if (settled || accepting) settledMaps()
  const suffixes = numbered ? ['a', 'b', 'c', 'd', 'e', 'f'] : settled ? ['a', 'b', 'c'] : ['a', 'b', 'c', 'd']
  for (const suffix of suffixes) {
    const name = prefix + suffix
    const profile = { name, uuid: nameToMcOfflineUUID(name), receivedStarter: true,
      briefed: true, tutorialDone: true, level: 8, money: 150000, loadout: {}, stash: [] }
    if (accepting) {
      // The login save can publish defaults after spawn. Compare explicit values in both snapshots.
      profile.secure = [{ id: 'screws', amount: 2 }]
      profile.reports = []
      profile.escortEscrow = 0
      profile.autoInsure = true
      profile.loadout[39] = { id: 'helmet_6', amount: 1, uid: 'gear-' + suffix }
    }
    if (settled || accepting) {
      // Keep random extraction objectives from changing the balances under test.
      profile.taskDay = Math.floor((Date.now() - 14400000) / 86400000)
      profile.tasks = ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 10 }))
    }
    fs.writeFileSync(file(suffix), JSON.stringify(profile), { flag: 'wx' })
  }
  await start()
  if (numbered) {
    await numberedParty(...await Promise.all(suffixes.slice(0, 3).map(login)), false)
    await numberedParty(...await Promise.all(suffixes.slice(3).map(login)), true)
    await stop()
    return
  }
  const players = await Promise.all(suffixes.map(login))
  if (accepting) await acceptWaiting(...players)
  else if (succession) await successionParty(...players)
  else if (settled) await settledParty(...players)
  else {
    await exercise(...players)
    await recheck(...players)
  }
  await stop()
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => bot.lines.slice(-6)), server?.log)
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
