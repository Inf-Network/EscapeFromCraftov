// After installDist, run once with no arguments and again with --multiple for the exported proving terrain.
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
const { simplify } = fromBot('prismarine-nbt')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const host = '127.0.0.1', port = 27655
const multiple = process.argv.includes('--multiple')
const home = { x: 8.5, y: 65, z: multiple ? 95.5 : 8.5 }
const ferry = { x: 13.5, y: 65, z: 92.5 }
const prefix = 'eg' + randomBytes(4).toString('hex')
const clients = new Set()
let cwd, child, failure, closed = false, log = ''

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

async function wait (check, what, timeout = 15000) {
  const end = Date.now() + timeout
  for (;;) {
    if (failure) throw failure
    if (closed) throw Error('unexpected server exit')
    const result = check()
    if (result) return result
    if (Date.now() > end) throw Error(`timeout: ${what}`)
    await sleep(35)
  }
}

function file (name) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(name) + '.json')
}

async function start () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'use a linked worktree')
  assert.deepEqual(listener(), [])
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/entry-guide-'))
  const content = ['maps/training.yml', 'templates/craftov_tpl_training']
  if (multiple) content.push('templates/craftov_tpl_proving')
  for (const relative of content) {
    const source = path.join(root, 'build/world-content', relative)
    const target = path.join(cwd, 'content', relative)
    fs.accessSync(source, fs.constants.R_OK)
    fs.mkdirSync(path.dirname(target), { recursive: true })
    fs.symlinkSync(source, target)
  }
  if (multiple) {
    // All four starts are outside both circles, closer to the paid ferry than the permanent exit.
    const spawns = [1, 2, 3, 4].map(group => ({ group, y: 65, x: group <= 2 ? 13.5 : 15.5, z: 95.5 + group % 2 }))
    const extracts = [
      { ...home, id: 'home', name: '常驻撤离点', type: 'ALWAYS', radius: 2, seconds: 3 },
      { ...ferry, id: 'ferry', name: '渡船', type: 'PAID', cost: 100, radius: 1.5, seconds: 5 }
    ]
    fs.writeFileSync(path.join(cwd, 'content/maps/proving.yml'), JSON.stringify({
      id: 'proving', name: '试验场', spawns, extracts
    }), { flag: 'wx' })
  }
  fs.mkdirSync(path.dirname(file(prefix)), { recursive: true })
  for (const [suffix, tutorialMask] of [['a', 39], ['b', 0], ['c', 0], ['d', 16]]) {
    const name = prefix + suffix
    fs.writeFileSync(file(name), JSON.stringify({ uuid: nameToMcOfflineUUID(name), name, tutorialMask,
      receivedStarter: true, briefed: true, money: 100000, level: 9, loadout: {}, stash: [] }), { flag: 'wx' })
  }
  child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    JAVA_OPTS: '-Djava.awt.headless=true -Dminestom.chunk-view-distance=6', CRAFTOV_PORT: String(port),
    CRAFTOV_CONTENT: 'content', CRAFTOV_AUTH: 'local', CRAFTOV_MAX_SQUADS: '4', CRAFTOV_WAIT_SECONDS: '3'
  } })
  child.once('close', () => { closed = true })
  child.on('error', error => { failure = error })
  child.stdin.on('error', error => { failure = error })
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', data => { log += data })
  await wait(() => log.includes(`${host}:${port} maps=[proving]`), 'private server', 45000)
}

async function join (suffix, enhanced) {
  assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ host, port, username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
  clients.add(bot)
  bot.lines = []
  bot.frames = 0
  bot.paidHud = false
  bot._client.on('boss_bar', packet => {
    if (!enhanced && packet.title && JSON.stringify(simplify(packet.title)).includes('渡船')) bot.paidHud = true
  })
  bot.on('messagestr', (text, type) => { if (type !== 'game_info') bot.lines.push(text) })
  bot.once('end', () => clients.delete(bot))
  bot.on('error', error => { failure = error })
  bot.on('kicked', reason => { failure = Error(JSON.stringify(reason)) })
  const send = (channel, version) => bot._client.write('custom_payload', { channel, data: Buffer.from([version]) })
  bot._client.on('custom_payload', ({ channel, data }) => {
    if (enhanced && channel === 'craftov:hello') send(channel, 1)
    if (enhanced && channel === 'craftov:hud_offer' && data[0] === 1) {
      send('craftov:hud_ack', 1)
      send('craftov:hud_caps', 2)
    }
    if (channel === 'craftov:hud') {
      bot.frames++
      if (enhanced && data.includes('渡船')) bot.paidHud = true
      if (enhanced && bot.frames % 4 === 0) send('craftov:hud_ack', 1)
    }
  })
  bot.profile = () => JSON.parse(fs.readFileSync(file(username), 'utf8'))
  bot.expect = (text, from = 0) => wait(() => bot.lines.slice(from).find(line => line.includes(text)), `${username} ${text}`)
  bot.ask = (cmd, text) => {
    const mark = bot.lines.length
    bot.chat('/cv ' + cmd)
    return bot.expect(text, mark)
  }
  await bot.expect('独立测试档案')
  return bot
}

function checkLanding (lines, guided, returning = false) {
  const directions = lines.filter(line => line.includes('/cv exits'))
  assert.equal(directions.length, 1, JSON.stringify(lines))
  assert.match(directions[0], /行动 #\d+ .*常驻撤离点/)
  assert.equal(lines.filter(line => line.includes('行动简报')).length, returning ? 0 : 1)
  assert.equal(lines.filter(line => line.includes('重置读秒')).length, guided ? 1 : 0)
  if (guided) assert(directions[0].endsWith('新手指引 · /cv exits 查看撤离点，导航箭头指向最近可用点。进入常驻撤离区等待读秒，离开该区会重置读秒。'))
  else assert(directions[0].endsWith('/cv exits 查看全部撤离点'))
}

async function deploy (players, guided) {
  const starts = players.map(bot => bot.lines.length)
  await Promise.all(players.map(bot => bot.ask('queue proving NORMAL solo', '撤离保留配装')))
  const raid = players[0].profile().activeRaid
  assert(raid)
  for (const [i, bot] of players.entries()) {
    assert.equal(bot.profile().activeRaid, raid)
    checkLanding(bot.lines.slice(starts[i]), guided.includes(bot))
    const mark = bot.lines.length
    await bot.ask('exits', '等待 3 秒')
    if (multiple) {
      const paid = await bot.expect('渡船', mark)
      assert.match(paid, /付费撤离.*已开放.*费用 ◈100/)
    }
  }
  return raid
}

async function exercise () {
  const a = await join('a', false)
  let b = await join('b', true)
  const c = await join('c', false), d = await join('d', true)
  for (const [command, title] of [['range', '个人靶场'], ['training', '训练行动']]) {
    await c.ask(command, '已进入' + title)
    await c.ask('leave', '原配装已恢复')
  }
  assert(!c.lines.some(line => line.includes('重置读秒') || line.includes('行动简报')))
  await c.ask('guide skip', '已跳过')
  assert(c.profile().guideMuted)
  console.log('PASS private range and training without raid advice')

  const raid = await deploy([a, b, c, d], [a, b])
  await wait(() => b.frames && d.frames, 'negotiated INF HUD')
  assert.equal(a.frames + c.frames, 0)
  if (multiple) {
    await wait(() => a.paidHud && b.paidHud, 'vanilla boss bar and INF both point to the ferry')
    for (const bot of [a, b]) {
      const { x, z } = bot.entity.position
      const distance = p => Math.hypot(x - p.x, z - p.z)
      assert(distance(ferry) > 1.5 && distance(ferry) < distance(home))
    }
    console.log('PASS vanilla and INF navigate to the nearer paid ferry while the guide scopes reset to the permanent exit')
  }
  await wait(() => a.profile().tutorialMask === 47 && b.profile().tutorialMask === 8, 'deployment bits')
  assert(!a.profile().tutorialDone && !b.profile().tutorialDone)
  console.log('PASS mixed vanilla and INF seats, early deployment, muted and previously extracted players')

  const original = b.profile()
  b.quit()
  await wait(() => !clients.has(b), 'disconnect')
  b = await join('b', true)
  await b.expect('撤离保留配装')
  await wait(() => b.frames, 'reconnected INF HUD')
  checkLanding(b.lines, false, true)
  assert.deepEqual(b.profile(), original)
  await b.ask('exits', '等待 3 秒')
  console.log('PASS same raid reconnect keeps the normal navigation link without a second guide')

  const { x, z } = a.entity.position
  await a.look(Math.atan2(x - home.x, z - home.z), 0, true)
  a.setControlState('forward', true)
  try { await wait(() => Math.hypot(a.entity.position.x - home.x, a.entity.position.z - home.z) < 1, 'walk to exit') } finally { a.clearControlStates() }
  await a.expect('撤离成功')
  await a.expect('新手指引完成！奖励 ◈20000')
  assert.equal(a.profile().tutorialMask, 63)
  assert(a.profile().tutorialDone)
  await Promise.all([b, c, d].map(bot => bot.ask('leave confirm', '已放弃')))
  await c.ask('guide start', '已开启')
  assert.notEqual(await deploy([a, b, c], [b, c]), raid)
  await Promise.all([a, b, c].map(bot => bot.ask('leave confirm', '已放弃')))
  assert.equal(a.lines.filter(line => line.includes('新手指引完成')).length, 1)
  assert.equal(a.lines.filter(line => line.includes('重置读秒')).length, 1)
  assert.equal(a.profile().reports.length, 2)
  console.log('PASS permanent exit, one reward, new seat after a failed raid and resuming the guide')
}

async function stop () {
  for (const bot of clients) bot.quit()
  if (child && !closed) {
    child.stdin.end('stop\n')
    for (let n = 0; n < 600 && !closed; n++) await sleep(50)
    if (!closed) { child.kill('SIGKILL'); throw Error('private server shutdown timed out') }
    assert.equal(child.exitCode, 0)
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
  assert.deepEqual(listener(), [])
  assert(!log.includes(' ERROR '), log.slice(-1800))
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
start().then(exercise).finally(stop).catch(error => {
  console.error(error, log.slice(-1800))
  process.exitCode = 1
})
