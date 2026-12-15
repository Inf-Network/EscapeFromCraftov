// Run after installDist. Only the temporary copy of the console accepts fixed event coordinates.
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
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib/*')
const port = 26546
const prefix = 'oa' + randomBytes(4).toString('hex')
const clients = new Set()
let cwd, child, log, failure, closed, stopping, serial = 0

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

async function wait (test, what, timeout = 15000) {
  const end = Date.now() + timeout
  while (Date.now() < end) {
    if (failure) throw failure
    if (!stopping && closed) throw Error('child exited')
    const value = test()
    if (value) return value
    await sleep(25)
  }
  throw Error('timeout: ' + what)
}

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(prefix + suffix) + '.json')
}

function prepare () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  cwd = fs.mkdtempSync(path.join(root, 'build/offline-area-'))
  execFileSync('python3', ['-B', '-c', `
import shutil, sys, yaml
from pathlib import Path
base = Path(sys.argv[1]); out = Path('content'); (out/'maps').mkdir(parents=True)
data = yaml.safe_load((base/'maps/proving.yml').read_text())
for template in ['craftov_lobby', data['template']]:
    shutil.copytree(base/'templates'/template, out/'templates'/template)
data.update(spawns=[dict(group=g,x=x,y=65,z=95.5,yaw=180) for g,x in [(1,13.5),(2,21.5)]],
            containers=[],ai=[],bosses=[])
(out/'maps/proving.yml').write_text(yaml.safe_dump(data, allow_unicode=True))
`, path.join(root, 'build/world-content')], { cwd })
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  for (const suffix of ['live', 'stop', 'crash', 'other']) {
    const name = prefix + suffix
    const record = { name, uuid: nameToMcOfflineUUID(name), money: 75000, level: 6, rankPoints: 1000,
      receivedStarter: true, briefed: true, tutorialDone: true, autoInsure: true,
      loadout: { 38: { id: 'armor_2', amount: 1, uid: 'area-' + suffix, dura: 30 } },
      secure: [{ id: 'pocket_watch', amount: 1, uid: 'safe-' + suffix }] }
    fs.writeFileSync(file(suffix), JSON.stringify(record), { flag: 'wx' })
  }
  // Only the private stdin pipe may select a raid. Keep the installed gameplay classes unchanged.
  const source = fs.readFileSync(path.join(root, 'platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Server.java'), 'utf8')
  const anchor = 'if (line.trim().equalsIgnoreCase("stop"))'
  assert.equal(source.split(anchor).length, 2)
  const fixture = source.replace(anchor, `if (line.startsWith("area ")) {
      var args = line.split(" ");
      next(() -> {
          var raid = game.raidAccess(java.util.UUID.fromString(args[1]));
          if (raid == null) throw new AssertionError("missing raid");
          RaidEvents.impact(raid, new net.minestom.server.coordinate.Pos(13.5, 65, 95.5));
          System.out.println("area done " + args[2] + ".");
      });
      continue;
  }
  ${anchor}`)
  fs.writeFileSync(path.join(cwd, 'Server.java'), fixture, { flag: 'wx' })
  execFileSync('javac', ['-J-Djava.awt.headless=true', '-proc:none', '-cp', lib, '-d', 'classes', 'Server.java'], { cwd })
}

async function start () {
  assert.deepEqual(listener(), [])
  assert(!child || closed)
  log = ''
  stopping = closed = false
  child = spawn('java', ['-Djava.awt.headless=true', '-cp', 'classes' + path.delimiter + lib,
    'net.infnetwork.snowball.craftov.minestom.Server'], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    ...require('./spawn-fixture'), CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port),
    CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_CONTENT: 'content', CRAFTOV_RECONNECT_SECONDS: '60'
  } })
  child.once('close', () => { closed = true })
  child.on('error', e => { failure = e })
  child.stdin.on('error', e => { if (!stopping) failure = e })
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', chunk => { log += chunk })
  await wait(() => log.includes(`127.0.0.1:${port} maps=[proving]`), 'own server', 45000)
}

async function stop (crash = false) {
  stopping = true
  if (crash) assert(child.kill('SIGKILL'))
  else child.stdin.end('stop\n')
  await wait(() => closed && !clients.size, 'shutdown', 30000)
  if (crash) assert.equal(child.signalCode, 'SIGKILL')
  else assert.equal(child.exitCode, 0)
  assert(!/ERROR|Exception|AssertionError/.test(log), log.slice(-2000))
  assert.deepEqual(listener(), [])
}

async function login (suffix) {
  assert.deepEqual(listener(), [`p${child.pid}`, `n127.0.0.1:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  bot.lines = []
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.once('end', () => { if (clients.delete(bot) && !stopping && !bot.leaving) failure = Error('lost ' + username) })
  bot.on('error', error => { if (!stopping) failure = error })
  bot.expect = (s, from = 0) => wait(() => bot.lines.slice(from).find(line => line.includes(s)), username + ' ' + s)
  bot.ask = (cmd, s) => {
    const from = bot.lines.length
    bot.chat('/cv ' + cmd)
    return bot.expect(s, from)
  }
  bot.profile = () => JSON.parse(fs.readFileSync(file(suffix)))
  await bot.expect('独立测试档案')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

async function disconnect (bot) {
  bot.leaving = true
  bot.quit()
  await wait(() => !clients.has(bot), 'logout')
}

async function impact (witness) {
  const token = ++serial
  child.stdin.write(`area ${witness._client.uuid} ${token}\n`)
  await wait(() => log.includes(`area done ${token}.`), 'event on raid tick')
}

const entities = (bot, kind) => Object.values(bot.entities).filter(e => e.name === kind)
const models = bot => entities(bot, 'mannequin')
async function deploy (key) {
  const owner = await login(key)
  const before = owner.profile()
  const witness = await login(key + 'w')
  for (const p of [owner, witness]) await p.ask('queue proving NORMAL', '已加入匹配')
  for (const p of [owner, witness]) await p.expect('行动 #')
  assert.equal(owner.profile().activeRaid, witness.profile().activeRaid)
  assert(owner.profile().deployment)
  await wait(() => owner.entity.position.x === 13.5 && witness.entity.position.x === 21.5, 'fixed test spawns')
  await disconnect(owner)
  await wait(() => models(witness).length === 1, 'offline seat')
  return { owner, witness, before }
}

async function outcome () {
  const a = await deploy('live')
  const b = await deploy('other')
  assert.notEqual(a.owner.profile().activeRaid, b.owner.profile().activeRaid)
  const departure = a.owner.profile()
  await impact(a.witness)
  assert.deepEqual(a.owner.profile(), departure)
  await a.witness.ask('vitals', '生命 100/100')
  const back = await login('live')
  await back.expect('行动 #')
  await wait(() => !models(a.witness).length, 'old avatar cleared')
  await back.ask('vitals', '生命 15/100')
  await impact(a.witness)
  await back.ask('vitals', '生命 15/100')
  assert.deepEqual(back.profile(), departure)
  await disconnect(back)
  await wait(() => models(a.witness).length === 1, 'replacement avatar')
  await impact(a.witness)
  await impact(a.witness)
  await wait(() => !a.owner.profile().activeRaid && !models(a.witness).length && entities(a.witness, 'interaction').length === 1, 'committed loss')
  const saved = a.owner.profile()
  assert.equal(saved.stats.deaths, 1)
  assert.equal(saved.stats.raids, 1)
  assert.equal(saved.reports.length, 1)
  assert.match(saved.reports[0].outcome, /断线后阵亡 · 区域事件/)
  assert.deepEqual(saved.secure, a.before.secure)
  assert(!saved.deployment && !saved.mail.length)
  const other = await login('other')
  await other.expect('行动 #')
  await other.ask('vitals', '生命 100/100')
  await sleep(2200)
  await impact(b.witness)
  await other.ask('vitals', '生命 15/100')
  await a.witness.ask('leave confirm', '行动结算')
  assert.equal(a.witness.profile().stats.kills ?? 0, 0)
  for (const p of [other, b.witness]) await p.ask('leave confirm', '行动结算')
  for (const p of [a.witness, other, b.witness]) await disconnect(p)
  console.log('PASS same map, two raids, online and offline 100 -> 15, grace, replacement, one loss and no player credit')
  return saved.reports
}

async function recovery (key, reports) {
  const { witness, before } = await deploy(key)
  await impact(witness)
  const back = await login(key)
  await back.expect('行动 #')
  await back.ask('vitals', '生命 15/100')
  await disconnect(back)
  await wait(() => models(witness).length === 1, 'detached before stop')
  await stop(key === 'crash')
  await start()
  const restored = await login(key)
  await restored.ask('status', '大厅')
  const p = restored.profile()
  assert(!p.activeRaid && !p.deployment)
  assert.deepEqual(p.loadout, before.loadout)
  assert.deepEqual(p.secure, before.secure)
  assert.equal(p.money, before.money)
  assert.equal(p.reports.length, 0)
  assert.equal(p.claims.length, 0)
  assert.equal(p.mail.length, 1)
  const dead = await login('live')
  await dead.ask('status', '大厅')
  assert.deepEqual(dead.profile().reports, reports)
  assert.equal(dead.profile().stats.deaths, 1)
  assert.equal(dead.profile().mail.length, 0)
  await disconnect(dead)
  await disconnect(restored)
  const again = await login(key)
  await again.ask('status', '大厅')
  assert.equal(again.profile().mail.length, 1)
  await disconnect(again)
  console.log('PASS', key, 'restored original gear, secure storage and balance, one compensation, no rollback of the earlier death')
}

async function run () {
  prepare()
  await start()
  const reports = await outcome()
  await recovery('stop', reports)
  await recovery('crash', reports)
  await stop()
}

run().catch(error => {
  console.error(error, [...clients].map(p => [p.username, p.lines.slice(-5)]), log?.slice(-1800))
  process.exitCode = 1
}).finally(async () => {
  stopping = true
  for (const p of clients) p.quit()
  if (child?.pid && !closed) {
    child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
