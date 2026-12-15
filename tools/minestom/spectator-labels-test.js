// Private spectator labels, saved receipts and live squad chat. The only host is our own headless child on loopback.
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { createRequire } = require('node:module')
const { randomBytes } = require('node:crypto')
const { setTimeout: sleep } = require('node:timers/promises')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { simplify } = fromBot('prismarine-nbt')
const privateNames = process.argv.includes('--private')
assert.deepEqual(process.argv.slice(2), privateNames ? ['--private'] : [])
assert(fs.statSync(path.join(root, '.git')).isFile())
const port = 26445
const cwd = fs.mkdtempSync(path.join(root, 'build/spectator-labels-'))
const prefix = 'sp' + randomBytes(4).toString('hex')
const clients = new Set()
let server, log = '', failure

async function wait (test, what, timeout = 14000) {
  const end = Date.now() + timeout
  while (Date.now() < end) {
    if (failure) throw failure
    if (server.exitCode != null || server.signalCode != null) throw Error('Server exited')
    const value = test()
    if (value) return value
    await sleep(35)
  }
  throw Error('Timeout: ' + what)
}

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

async function start () {
  assert.deepEqual(listener(), [])
  // Only change the two spawn groups and disable random encounters in a private export.
  execFileSync('python3', ['-B', '-c', `
import shutil, sys, yaml
from pathlib import Path
base = Path(sys.argv[1]); out = Path('content'); (out / 'maps').mkdir(parents=True)
data = yaml.safe_load((base / 'maps/proving.yml').read_text())
for template in ['craftov_lobby', data['template']]:
    shutil.copytree(base/'templates'/template, out/'templates'/template)
data.update(spawns=[dict(group=1,x=13.5,y=65,z=95.5,yaw=180),dict(group=2,x=13.5,y=65,z=93.0,yaw=0)],ai=[],bosses=[])
(out/'maps/proving.yml').write_text(yaml.safe_dump(data,allow_unicode=True))
`, path.join(root, 'build/world-content')], { cwd })
  server = spawn(path.join(root, 'platform/minestom/build/install/craftov/bin/craftov'), [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8',
    JAVA_OPTS: '-Djava.awt.headless=true', HOME: cwd, TMPDIR: cwd, CRAFTOV_META: String(privateNames),
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_CONTENT: 'content'
  } })
  server.on('error', e => { failure = e })
  for (const stream of [server.stdout, server.stderr]) stream.setEncoding('utf8').on('data', chunk => { log += chunk })
  await wait(() => /^Done \(.*\)! Craftov .* 127\.0\.0\.1:26445 maps=\[proving\]/m.test(log), 'own server', 45000)
}

function plain (value) {
  if (!value) return ''
  if (typeof value === 'string') return value
  if (Array.isArray(value)) return value.map(plain).join('')
  return plain(value.text) + plain(value.extra)
}

async function login (suffix) {
  assert.deepEqual(listener(), [`p${server.pid}`, `n127.0.0.1:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, version: '1.21.11', username, auth: 'offline', viewDistance: 'tiny' })
  clients.add(bot)
  bot.lines = []
  bot.cameras = []
  bot.positions = new Set()
  bot.bars = new Map()
  bot.cues = []
  bot.labels = []
  bot.metadata = []
  bot.dialogs = []
  bot._client.on('show_dialog', packet => bot.dialogs.push(simplify(packet.dialog.data)))
  bot._client.on('boss_bar', p => {
    if (p.action === 1) bot.bars.delete(p.entityUUID)
    if (p.title) {
      const title = plain(simplify(p.title))
      bot.bars.set(p.entityUUID, title)
      if (title.includes('正在观战队友')) bot.labels.push(title)
    }
  })
  bot._client.on('action_bar', packet => bot.cues.push(plain(simplify(packet.text))))
  bot._client.on('entity_metadata', packet => bot.metadata.push(JSON.stringify(packet.metadata, (_, v) =>
    typeof v === 'bigint' ? v.toString() : v)))
  bot._client.on('packet', (p, meta) => {
    if (['sync_entity_position', 'entity_teleport', 'rel_entity_move', 'entity_move_look', 'spawn_entity'].includes(meta.name)) {
      bot.positions.add(p.entityId)
    }
  })
  bot._client.on('camera', packet => bot.cameras.push(packet.cameraId))
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.on('error', e => { failure = e })
  bot.once('end', () => { if (clients.delete(bot)) failure = Error('Unexpected disconnect ' + username) })
  bot.expect = (text, index = 0) => wait(() => bot.lines.slice(index).find(s => s.includes(text)), `${username} ${text}`)
  bot.ask = (cmd, text) => {
    const index = bot.lines.length
    bot.chat(cmd)
    return bot.expect(text, index)
  }
  bot.disconnect = () => { clients.delete(bot); bot.quit() }
  await bot.expect('独立测试档案')
  bot.profile = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')))
  return bot
}

async function side (bot, direction) {
  await bot.look(Math.PI * direction / 2, 0, true)
  bot.setControlState('forward', true)
  await wait(() => Math.abs(bot.entity.position.x - 13.5) >= 3, 'mate separates')
  bot.clearControlStates()
  await sleep(250)
}

async function shift (bot) {
  bot.setControlState('sneak', true)
  await sleep(220)
  bot.setControlState('sneak', false)
  await sleep(180)
}

const receipts = bot => bot.lines.filter(line => line.startsWith('本人结算'))
const results = bot => bot.dialogs.filter(dialog => dialog.title.text === '行动结算')

function expectedReceipt (r) {
  const points = r.rankDelta > 0 ? '+' + r.rankDelta : r.rankDelta
  return `本人结算 · 阵亡 · ${r.map} · ${r.tier} · ${Math.floor(r.seconds / 60)}分${r.seconds % 60}秒` +
    ` · 损失 ◈${r.lostValue.toLocaleString('en-US')} · 击败干员 ${r.kills} · 守卫 ${r.aiKills}` +
    ` · 经验 +${r.xp} · 排位分 ${points} · /cv report 重看`
}

async function chat (sender, recipients, viewer, channel = '小队') {
  const token = 'signal' + randomBytes(6).toString('hex')
  sender.chat(token)
  for (const receiver of recipients) await receiver.expect(token)
  await sleep(220)
  for (const actor of clients) {
    const messages = actor.lines.filter(line => line.includes(token))
    assert.equal(messages.length, Number(recipients.includes(actor)), `${sender.username} -> ${actor.username}: ${messages}`)
    for (const line of messages) {
      assert(line.startsWith(`[${channel}] `), line)
      if (privateNames && channel === '小队' && (sender === viewer || actor === viewer)) {
        const seat = ['a', 'b', 'c'].indexOf(sender.username.slice(-1)) + 1
        assert(seat > 0)
        assert.equal(line, `[小队] ${seat} 号 » ${token}`)
      } else assert(line.includes(sender.username), line)
    }
  }
}

async function scenario () {
  const [victim, first, second, rival] = await Promise.all(['a', 'b', 'c', 'd'].map(login))
  for (const mate of [first, second]) {
    await victim.ask('/party invite ' + mate.username, '已发出邀请')
    await mate.ask('/party accept', '已加入小队')
  }
  for (const p of [victim, rival]) await p.ask('/cv queue proving NORMAL', '已加入匹配')
  for (const p of clients) await p.expect('行动 #')
  await sleep(650)
  await Promise.all([side(first, 1), side(second, -1)])
  const lobby = await login('f')
  const late = await login('e')
  await late.ask('/cv queue proving NORMAL', '已加入匹配')
  await late.expect('行动 #')
  assert.notEqual(late.profile().activeRaid, victim.profile().activeRaid)
  await sleep(500)
  assert(!late.positions.has(victim.entity.id), 'cross-raid movement leaked into a later match')
  assert(!victim.positions.has(late.entity.id), 'late match visible to first match')
  for (let i = 0; i < 20 && victim.profile().activeRaid; ++i) {
    const target = rival.entities[victim.entity.id]
    assert(target, 'victim in original raid')
    await rival.lookAt(target.position.offset(0, 1.3, 0), true)
    await sleep(110)
    rival.attack(target)
    await sleep(520)
  }
  await victim.expect('行动中阵亡')
  await victim.expect('击杀回放')
  const saved = victim.profile()
  assert(!saved.activeRaid && !saved.deployment)
  assert.equal(saved.stats.deaths, 1)
  assert.equal(saved.stats.raids, 1)
  assert.equal(saved.reports.length, 1)
  const summary = expectedReceipt(saved.reports[0])
  assert.equal(await victim.ask('/cv report', '击杀回放'), '击杀回放 · 按 Shift 跳过')
  assert.deepEqual(receipts(victim), [])
  assert.deepEqual(results(victim), [])
  assert(victim.cameras.some(id => id !== victim.entity.id))
  victim.positions.clear()
  victim.metadata.length = 0
  assert.equal(victim.labels.length, 0, 'target disclosed in replay')
  await sleep(350)
  for (const p of [first, second, rival, late]) {
    assert(!victim.entities[p.entity.id], `live entity leaked ${p.username}`)
    assert(!p.entities[victim.entity.id], `camera leaked ${p.username}`)
    assert(!victim.positions.has(p.entity.id), 'received live position in replay')
    assert(!p.positions.has(victim.cameras.at(-1)), 'private camera coordinates leaked')
    assert.deepEqual(p.cameras, [])
  }
  console.log('PASS saved once before playback, private camera, no live or foreign players')
  await chat(victim, [], victim)
  await chat(first, [first, second], victim)
  if (!privateNames) await shift(victim)
  const targets = [first, second]
  const label = p => {
    const number = (targets.indexOf(p) + 2) + ' 号'
    return '正在观战队友 ' + (privateNames ? number : `${p.username}（${number}）`)
  }
  const caption = p => label(p) + ' · 按 Shift 返回大厅'
  const entered = await victim.expect('正在观战队友')
  const initial = targets.find(p => entered === caption(p))
  assert(initial, `unexpected spectator caption: ${entered}`)
  const other = initial === first ? second : first
  let expectedCount = 1 // One automatic receipt, subsequent messages only on demand.
  const verify = async p => {
    await wait(() => [...victim.bars.values()].includes(caption(p)) && victim.cues.at(-1) === label(p), 'current label')
    await wait(() => {
      const camera = victim.entities[victim.cameras.at(-1)]
      return camera && camera.position.distanceTo(p.entity.position) < 0.25
    }, 'private camera matches the named teammate')
    assert.equal(victim.bars.size, 1)
    const camera = victim.cameras.at(-1)
    assert.deepEqual(receipts(victim), Array(expectedCount).fill(summary))
    assert.equal(await victim.ask('/cv report 1', '正在观战队友'), caption(p))
    assert.equal(await victim.ask('/cv report', '本人结算'), summary)
    assert.equal(await victim.ask('/cv status', '正在观战队友'), caption(p))
    assert.deepEqual(receipts(victim), Array(++expectedCount).fill(summary))
    assert(!victim.lines.some(line => /^(行动结算|战报 #)|已返回大厅/.test(line)))
    assert.deepEqual(results(victim), [])
    assert.equal(victim.cameras.at(-1), camera)
    for (const actor of [first, second, rival, late]) {
      assert.deepEqual(receipts(actor), [])
      assert(!summary.includes(actor.username) && !summary.includes(actor._client.uuid))
      assert(!victim.positions.has(actor.entity.id), 'original actor movement leaked')
      assert(!victim.metadata.some(text => text.includes(actor.username) || text.includes(actor._client.uuid)), 'actor identity leaked')
      assert(!actor.labels.length && !actor.cues.some(s => s.includes('正在观战队友')))
      assert(!actor.lines.some(s => s.includes('正在观战队友')))
    }
    assert.deepEqual(victim.profile(), saved)
  }
  await verify(initial)
  await chat(victim, [victim, first, second], victim)
  await chat(other, [first, second, victim], victim)
  await chat(rival, [rival], victim)
  await chat(late, [late], victim)
  await chat(lobby, [lobby], victim, '大厅')
  const bar = [...victim.bars.keys()][0]
  const mark = victim.lines.length
  if (privateNames) initial.disconnect()
  else await initial.ask('/cv leave confirm', '已放弃')
  await victim.expect(caption(other), mark)
  await verify(other)
  await chat(victim, [victim, other], victim)
  await chat(other, [victim, other], victim)
  await sleep(500)
  assert.deepEqual([...victim.bars.keys()], [bar])
  assert.deepEqual(victim.labels, [caption(initial), caption(other)])
  assert.deepEqual(victim.cues.filter(s => s.includes('正在观战队友')), [label(initial), label(other)])
  assert(!victim.lines.slice(mark).some(s => s === caption(initial)))
  console.log('PASS private camera, chat, bar and switch cues', victim.labels)
  if (privateNames) await other.ask('/cv leave confirm', '已放弃')
  else await shift(victim)
  await victim.expect('已返回大厅')
  await victim.ask('/cv status', '大厅')
  await wait(() => results(victim).length, 'detailed result on lobby arrival')
  const detail = results(victim)[0]
  assert(detail.actions.some(button => button.label === '个人战报'))
  assert(JSON.stringify(detail.body).includes('损失 ◈' + saved.reports[0].lostValue.toLocaleString('en-US')))
  await victim.ask('/cv report 1', '战报 #1')
  assert.equal(results(victim).length, 1)
  assert.equal(victim.lines.filter(line => line.startsWith('行动结算')).length, 1)
  assert.deepEqual(receipts(victim), Array(expectedCount).fill(summary))
  for (const actor of [first, second, rival, late]) assert.deepEqual(receipts(actor), [])
  console.log('PASS one automatic private receipt, two reviews, one detailed result', summary)
  assert(!victim.bars.has(bar))
  assert.equal(victim.cameras.at(-1), victim.entity.id)
  assert.equal(victim.cues.at(-1), '')
  assert.deepEqual(victim.profile(), saved)
  if (!privateNames) await chat(other, [other], victim)
  await chat(victim, [victim, lobby, privateNames ? other : initial], victim, '大厅')
  console.log('PASS live spectator chat, no playback, rival, cross-raid or lobby leakage, switch and clean return')
  console.log('PASS anonymous actors, unrelated raid, one settlement and clean return', privateNames ? 'private' : 'local')
}

async function run () {
  await start()
  await scenario()
}

run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(p => [p.username, p.labels, p.cues.slice(-2), p.lines.slice(-3)]), log.slice(-2000))
}).finally(async () => {
  for (const bot of clients) bot.disconnect()
  if (server?.pid && server.exitCode == null && server.signalCode == null) {
    server.stdin.write('stop\n')
    await new Promise(resolve => server.once('close', resolve))
    assert.equal(server.exitCode, 0)
  }
  assert.deepEqual(listener(), [])
  assert(!/ERROR|Exception|Opening replay|Advancing replay/.test(log), log.slice(-2000))
  fs.rmSync(cwd, { recursive: true, force: true })
})
