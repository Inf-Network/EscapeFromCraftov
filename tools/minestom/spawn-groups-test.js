// Run after installDist with the exported maps. No seed: check the actual group, not a lucky draw.
const assert = require('node:assert/strict')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const { createRequire } = require('node:module')
const fs = require('node:fs')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const port = 26951
const prefix = 'sg' + randomBytes(4).toString('hex')
const content = path.join(root, 'build/world-content')
const clients = new Set()
let cwd, child, closed, failure, log = ''

function listener () {
  const r = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (r.error || r.stderr || ![0, 1].includes(r.status)) throw r.error || Error(r.stderr)
  return r.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

async function wait (check, what, timeout = 15000) {
  const end = Date.now() + timeout
  while (Date.now() < end) {
    if (failure) throw failure
    if (closed) throw Error('Child exited')
    const result = check()
    if (result) return result
    await sleep(30)
  }
  throw Error('Timeout: ' + what)
}

async function join (suffix) {
  assert.deepEqual(listener(), [`p${child.pid}`, `n127.0.0.1:${port}`])
  const bot = mineflayer.createBot({ username: prefix + suffix, host: '127.0.0.1', port, auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
  clients.add(bot)
  const lines = []
  bot.cameras = []
  bot._client.on('camera', p => bot.cameras.push(p.cameraId))
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') lines.push(line) })
  bot.on('error', error => { failure = error })
  bot.once('end', () => { if (clients.delete(bot)) failure = Error(`Disconnected ${bot.username}: ${lines.slice(-3)}`) })
  bot.expect = (text, from = 0) => wait(() => lines.slice(from).find(line => line.includes(text)), bot.username + ' ' + text)
  bot.ask = (cmd, text) => {
    const from = lines.length
    bot.chat(cmd)
    return bot.expect(text, from)
  }
  bot.profile = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')))
  await bot.expect('独立测试档案')
  return bot
}

async function reconnect (bot) {
  const original = bot.profile()
  assert(original.activeRaid)
  clients.delete(bot)
  await new Promise(resolve => { bot.once('end', resolve); bot.quit() })
  await sleep(230)
  const next = await join(bot.username.slice(-1))
  assert.deepEqual(next.profile(), original)
  return next
}

const near = (bot, p) => Math.hypot(bot.entity.position.x - p.x, bot.entity.position.y - p.y, bot.entity.position.z - p.z) < 0.15
async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  assert.deepEqual(listener(), [])
  const points = JSON.parse(execFileSync('python3', ['-B', '-c',
    `import sys,json,yaml; print(json.dumps(yaml.safe_load(open(sys.argv[1]))['spawns']))`, path.join(content, 'maps/proving.yml')]))
  assert.equal(points.length, 12)
  cwd = fs.mkdtempSync(path.join(root, 'build/spawn-groups-'))
  child = spawn(path.join(root, 'platform/minestom/build/install/craftov/bin/craftov'), [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
    JAVA_OPTS: '-Djava.awt.headless=true', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_CONTENT: content,
    CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_ENTRY_CAMERA: 'true', CRAFTOV_RECONNECT_SECONDS: '12'
  } })
  child.on('error', error => { failure = error })
  child.stdin.on('error', error => { failure = error })
  child.once('close', () => { closed = true })
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', s => { log += s })
  await wait(() => log.includes(`127.0.0.1:${port} maps=`), 'own listener', 45000)
  const team = await Promise.all(['a', 'b', 'c', 'd'].map(join))
  const leader = team[0]
  for (const mate of team.slice(1, 3)) {
    await leader.ask('/party invite ' + mate.username, '已发出邀请')
    await mate.ask('/party accept', '已加入小队')
  }
  for (const captain of [leader, team[3]]) await captain.ask('/cv queue proving NORMAL', '已加入匹配')
  await wait(() => team.every(p => p.cameras.length && p.cameras[0] !== p.entity.id), 'private flights')
  const starts = team.map(p => points.find(s => near(p, s)))
  assert(starts.every(Boolean), JSON.stringify(team.map(p => p.entity.position)))
  assert.deepEqual(starts.slice(0, 3), points.filter(s => s.group === starts[0].group))
  assert.notEqual(starts[3].group, starts[0].group)
  assert.equal(starts[3], points.find(s => s.group === starts[3].group))
  console.log('PASS ordered private starts', starts.map(s => [s.group, s.x, s.y, s.z]))
  team[1] = await reconnect(team[1])
  await wait(() => team[1].cameras.length && near(team[1], starts[1]), 'second member resumed flight')
  team[2].chat('/cv skip')
  await Promise.all(team.map(p => p.expect('· proving · 小队 ')))
  await wait(() => team.every((p, i) => near(p, starts[i]) && p.cameras.at(-1) === p.entity.id), 'assigned landings')
  assert.equal(new Set(team.map(p => p.profile().activeRaid)).size, 1)
  assert(leader.profile().activeRaid)
  console.log('PASS three distinct squad positions, separate opponent, mid-flight reconnect, skip and landing')
  team[2] = await reconnect(team[2])
  await team[2].expect('· proving · 小队 ')
  await wait(() => near(team[2], starts[2]), 'third member reconnect')
  assert.equal(team[2].cameras.length, 0)
  console.log('PASS reconnect after landing retains the third point without replaying entry')
}

run().catch(error => { console.error(error, log.slice(-2500)); process.exitCode = 1 }).finally(async () => {
  for (const bot of [...clients]) { clients.delete(bot); bot.quit() }
  if (child && !closed) {
    child.stdin.write('stop\n')
    for (let i = 0; !closed && i < 300; i++) await sleep(50)
    if (!closed && child.pid && child.exitCode == null && child.signalCode == null) {
      child.kill('SIGKILL')
      await new Promise(resolve => child.once('close', resolve))
    }
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
  if (child) assert.equal(child.exitCode, 0)
})
