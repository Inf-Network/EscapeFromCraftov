// Local original-squad regression. The optional screenshot driver owns a separate client on loopback.
const assert = require('node:assert/strict')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { createRequire } = require('node:module')
const { randomBytes } = require('node:crypto')
const { setTimeout: sleep } = require('node:timers/promises')
const fs = require('node:fs')
const path = require('node:path')
const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { simplify } = fromBot('prismarine-nbt')
const camera = process.argv[2] === '--shots' ? process.argv[3] : null
assert(camera ? /^View[0-9a-f]{8}$/.test(camera) && [4, 5].includes(process.argv.length) : process.argv.length === 2)
const packed = camera && process.argv[4] === '--packed'
assert(!process.argv[4] || packed)
const host = '127.0.0.1', port = camera ? 27062 : 27061
const prefix = randomBytes(3).toString('hex')
const clients = new Set()
let cwd, server, failure, log = ''
function listener (port) {
  const r = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (r.error || r.stderr || ![0, 1].includes(r.status)) throw r.error || Error(r.stderr)
  return r.stdout.split('\n').filter(s => /^[pn]/.test(s))
}
async function wait (test, what, timeout = 15000) {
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
async function start () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  assert.deepEqual(listener(port), [])
  if (packed) assert.deepEqual(listener(27063), [])
  cwd = fs.mkdtempSync(path.join(root, 'build/raid-team-'))
  execFileSync('python3', ['-B', '-c', `
import shutil, sys, yaml
from pathlib import Path
base = Path(sys.argv[1]); out = Path('content'); (out / 'maps').mkdir(parents=True)
data = yaml.safe_load((base / 'maps/proving.yml').read_text())
for name in ['craftov_lobby', data['template']]:
    shutil.copytree(base/'templates'/name, out/'templates'/name)
gate = next(x for x in data['extracts'] if x['type']=='ALWAYS')
gate.update(x=20.5, y=65, z=94.25, radius=3, seconds=2)
data.update(spawns=[dict(group=1,x=13.5,y=65,z=95.5,yaw=180),dict(group=2,x=13.5,y=65,z=93,yaw=0)],
            ai=[],bosses=[],extracts=[gate])
(out/'maps/proving.yml').write_text(yaml.safe_dump(data,allow_unicode=True))
`, path.join(root, 'build/world-content')], { cwd })
  if (camera) {
    const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
    const uuid = nameToMcOfflineUUID(camera)
    const players = path.join(cwd, 'minestom-data/players')
    fs.mkdirSync(players, { recursive: true })
    fs.writeFileSync(path.join(players, uuid + '.json'), JSON.stringify({
      uuid, name: camera, receivedStarter: true, tutorialDone: true, briefed: true, level: 8, money: 75000
    }), { flag: 'wx' })
  }
  const pack = packed ? { CRAFTOV_PACK_FILE: path.join(root, 'build/minestom/pack/craftov.zip'), CRAFTOV_PACK_PORT: '27063' } : {}
  server = spawn(path.join(root, 'platform/minestom/build/install/craftov/bin/craftov'), [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    JAVA_OPTS: '-Djava.awt.headless=true', CRAFTOV_RECONNECT_SECONDS: camera ? '45' : '6', CRAFTOV_AUTH: 'local',
    CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_CONTENT: 'content', ...pack
  } })
  server.on('error', e => { failure = e })
  server.stdin.on('error', e => { failure = e })
  for (const stream of [server.stdout, server.stderr]) stream.setEncoding('utf8').on('data', chunk => { log += chunk })
  await wait(() => log.includes(`127.0.0.1:${port} maps=[proving]`), 'own server', 45000)
  if (packed) assert.deepEqual(listener(27063), [`p${server.pid}`, 'n127.0.0.1:27063'])
}
async function login (name) {
  assert.deepEqual(listener(port), [`p${server.pid}`, `n${host}:${port}`])
  const username = name + prefix
  const bot = mineflayer.createBot({ host, port, version: '1.21.11', username, auth: 'offline', viewDistance: 'tiny' })
  clients.add(bot)
  bot.lines = []
  bot._client.on('add_resource_pack', p => bot._client.write('resource_pack_receive', { uuid: p.uuid, result: 1 }))
  bot._client.on('show_dialog', p => { bot.dialog = simplify(p.dialog.data) })
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.on('error', e => { failure = e })
  bot.on('kicked', reason => { bot.kicked = JSON.stringify(reason) })
  bot.once('end', () => {
    if (clients.delete(bot) && !bot.failSave) failure = Error('Unexpected disconnect ' + username)
  })
  bot.expect = (text, from = 0) => wait(() => bot.lines.slice(from).find(s => s.includes(text)), username + ' ' + text)
  bot.ask = (cmd, text) => {
    const from = bot.lines.length
    bot.chat(cmd)
    return bot.expect(text, from)
  }
  bot.disconnect = () => { clients.delete(bot); bot.quit() }
  bot.profile = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')))
  await bot.expect('独立测试档案')
  return bot
}
async function rows (bot) {
  const before = bot.dialog
  bot.chat('/cv')
  const page = await wait(() => bot.dialog !== before && bot.dialog?.title.text === '行动终端' && bot.dialog, 'raid terminal')
  return page.body.flatMap(part => (part.contents.text ?? part.contents).split('\n')).filter(s => /^(存活|倒地|离线|已撤离|阵亡|失踪|部署中|重连中|结算中|状态未确认)/.test(s))
}
const alive = bot => '存活 ❤100 ' + bot.username
async function check (bot, ...expected) {
  const actual = await rows(bot)
  assert.deepEqual(actual, expected)
}
async function invite (leader, mate) {
  await leader.ask('/party invite ' + mate.username, '已发出邀请')
  await mate.ask('/party accept', '已加入小队')
}
async function walk (bot, extract) {
  await bot.look(extract ? -Math.PI / 2 : Math.PI / 2, 0, true)
  bot.setControlState('forward', true)
  await wait(() => extract ? bot.entity.position.x > 19 : bot.entity.position.x < 10.5, 'separate players')
  bot.clearControlStates()
}
// A separate disposable login holds the single profile writer ahead of the exit.
// Open the FIFO only once its reader is present, so no timing guess can produce a pass.
async function delayedExit (owner, viewer, expected) {
  const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
  const name = 'Delay' + prefix
  const uuid = nameToMcOfflineUUID(name)
  const pipe = path.join(cwd, 'minestom-data/players', uuid + '.json')
  execFileSync('mkfifo', [pipe])
  const loading = login('Delay').catch(error => { failure = error })
  const fd = await wait(() => {
    try { return fs.openSync(pipe, fs.constants.O_WRONLY | fs.constants.O_NONBLOCK) } catch (e) {
      if (e.code !== 'ENXIO') throw e
    }
  }, 'profile reader at FIFO', 6000)
  try {
    fs.unlinkSync(pipe)
    const before = owner.profile()
    assert(before.activeRaid)
    await walk(owner, true)
    const pending = '结算中 ' + owner.username
    const deadline = Date.now() + 6500
    while (true) {
      const panel = await rows(viewer)
      if (panel.includes(pending)) break
      assert.deepEqual(panel, [...expected, alive(owner)])
      assert(Date.now() < deadline, 'missing pending outcome')
      await sleep(200)
    }
    await sleep(300)
    await check(viewer, ...expected, pending)
    assert.deepEqual(owner.profile(), before)
    assert(!owner.lines.some(line => line.includes('撤离成功')))
  } finally {
    try { fs.writeSync(fd, JSON.stringify({ uuid, name, receivedStarter: true })) } finally { fs.closeSync(fd) }
  }
  const peer = await loading
  if (failure) throw failure
  peer.disconnect()
  await owner.expect('撤离成功，已返回大厅')
  assert(!owner.profile().activeRaid)
  await check(viewer, ...expected, '已撤离 ' + owner.username)
  console.log('PASS two pending terminal reads with unchanged disk profile, then committed extraction')
}

// The client is external to Mineflayer. Each step waits for both sides of the transition.
async function shots (leader, mate) {
  const input = require('node:readline').createInterface({ input: process.stdin })
  const commands = []
  input.on('line', line => commands.push(line))
  input.on('close', () => commands.push('closed'))
  async function stage (name) {
    console.log('STAGE ' + name + ' ' + server.pid)
    assert.equal(await wait(() => commands.shift(), name, 95000), name)
  }
  try {
    await stage('ready')
    if (packed) await wait(() => log.includes(`player=${camera} status=SUCCESSFULLY_LOADED`), 'client pack')
    await leader.ask('/party invite ' + camera, '已发出邀请')
    await stage('invite')
    await leader.ask('/cv queue proving NORMAL', '已加入匹配')
    await leader.expect('行动 #')
    await check(leader, alive(leader), alive(mate), '存活 ❤100 ' + camera)
    await stage('live')
    mate.disconnect()
    await leader.expect('已断线')
    await check(leader, alive(leader), '离线 ' + mate.username, '存活 ❤100 ' + camera)
    await stage('offline')
    const back = await login('Beryl')
    await back.expect('行动 #')
    await walk(back, true)
    await back.expect('撤离成功，已返回大厅')
    await check(leader, alive(leader), '已撤离 ' + back.username, '存活 ❤100 ' + camera)
    await leader.ask('/cv leave confirm', '已放弃')
    await stage('final')
  } finally { input.close() }
}

async function run () {
  await start()
  const [a, b] = await Promise.all([login('Aster'), login('Beryl')])
  await invite(a, b)
  if (camera) return shots(a, b)
  const c = await login('Cedar')
  await invite(a, c)
  const enemy = await login('Dawn')
  for (const actor of [a, enemy]) await actor.ask('/cv queue proving NORMAL', '已加入匹配')
  await Promise.all([...clients].map(bot => bot.expect('行动 #')))
  const raid = a.profile().activeRaid
  assert(raid && [...clients].every(bot => bot.profile().activeRaid === raid))
  await check(b, alive(a), alive(b), alive(c))
  await check(enemy, alive(enemy))
  c.disconnect()
  await b.expect('已断线')
  await check(b, alive(a), alive(b), '离线 ' + c.username)
  const back = await login('Cedar')
  await back.expect('行动 #')
  await check(b, alive(a), alive(b), alive(back))
  console.log('PASS fixed roster, same-instance opponents hidden, disconnect and rejoin')
  await walk(b, false)
  await delayedExit(back, b, [alive(a), alive(b)])
  const extracted = '已撤离 ' + back.username
  await check(b, alive(a), alive(b), extracted)
  await back.ask('/party leave', '已离开小队')
  const next = await login('Ember')
  await invite(back, next)
  const mark = back.lines.length
  await back.ask('/cv queue proving NORMAL', '已加入匹配')
  await back.expect('行动 #', mark)
  assert(back.profile().activeRaid && back.profile().activeRaid !== raid)
  await check(b, alive(a), alive(b), extracted)
  await check(back, alive(back), alive(next))
  console.log('PASS successful exit frozen across same-map redeployment with a different squad')
  let wounded = false, down = false
  for (let i = 0; i < 21 && a.profile().activeRaid; ++i) {
    const target = enemy.entities[a.entity.id]
    assert(target)
    await enemy.lookAt(target.position.offset(0, 1.3, 0), true)
    await sleep(110)
    enemy.attack(target)
    await sleep(520)
    const panel = await rows(b)
    assert.deepEqual(panel.slice(1), [alive(b), extracted])
    if (panel[0] === '倒地 ' + a.username) down = true
    if (/^存活 ❤[1-9]\d? /.test(panel[0])) {
      assert(panel[0].endsWith(' ' + a.username))
      wounded = true
    }
  }
  await a.expect('行动中阵亡')
  assert(wounded && down)
  await check(b, '阵亡 ' + a.username, alive(b), extracted)
  await check(back, alive(back), alive(next))
  await check(enemy, alive(enemy))
  console.log('PASS reduced HP, downed and committed defeat, no cross-raid updates')
  next.disconnect()
  await back.expect('已断线')
  await check(back, alive(back), '离线 ' + next.username)
  await wait(() => !next.profile().activeRaid, 'offline settlement')
  await sleep(300)
  await check(back, alive(back), '失踪 ' + next.username)
  await Promise.all([b, enemy, back].map(p => p.ask('/cv leave confirm', '已放弃')))
  a.disconnect()
  await wait(() => log.includes('Closed raid 1') && log.includes('Closed raid 2'), 'both raids reclaimed')
  console.log('PASS missing teammate, both raid instances reclaimed')

  const [owner, viewer] = await Promise.all([login('Flint'), login('Gale')])
  await invite(owner, viewer)
  await owner.ask('/cv queue proving NORMAL', '已加入匹配')
  await Promise.all([owner.expect('行动 #'), viewer.expect('行动 #')])
  await check(viewer, alive(owner), alive(viewer))
  // Reserve only this disposable account's temporary write path to force a real failed exit.
  const file = path.join(cwd, 'minestom-data/players', owner._client.uuid + '.json')
  const previous = fs.readFileSync(file)
  fs.writeFileSync(file + '.unsaved', 'fixture', { flag: 'wx' })
  owner.failSave = true
  await walk(owner, true)
  await wait(() => owner.kicked?.includes('档案读写失败') && !clients.has(owner), 'failed write disconnect')
  await check(viewer, '状态未确认', alive(viewer))
  assert.deepEqual(fs.readFileSync(file), previous)
  assert(!owner.lines.some(line => line.includes('撤离成功')))
  console.log('PASS failed exit commit publishes no outcome and leaves the saved deployment intact')
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(b => [b.username, b.lines.slice(-6)]), log.slice(-1100))
}).finally(async () => {
  for (const bot of clients) bot.disconnect()
  if (server && server.exitCode == null && server.signalCode == null) {
    server.stdin.end('stop\n')
    const kill = setTimeout(() => server.kill('SIGKILL'), 15000)
    await new Promise(resolve => server.once('close', resolve))
    clearTimeout(kill)
    assert.equal(server.exitCode, 0)
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
