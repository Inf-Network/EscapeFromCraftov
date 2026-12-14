// Run after :platform:minestom:installDist. The child and both accounts live under a fresh build directory.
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
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const port = 26447
const pack = require('./model-pack')(port)
const prefix = 'ad' + randomBytes(4).toString('hex')
const clients = new Set()
let child, cwd, failure, closed
let log = ''

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

async function wait (check, what, timeout = 12000) {
  const end = Date.now() + timeout
  while (true) {
    if (failure) throw failure
    if (closed) throw Error('Unexpected server exit')
    const result = check()
    if (result) return result
    if (Date.now() > end) throw Error(`Timeout: ${what}`)
    await sleep(20)
  }
}

async function start () {
  assert.deepEqual(listener(), [])
  fs.accessSync(launcher, fs.constants.X_OK)
  cwd = fs.mkdtempSync(path.join(root, 'build/admission-'))
  fs.writeFileSync(path.join(cwd, 'game.yml'), 'tiers:\n  NORMAL:\n    entry-fee: 1000\n')
  child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    JAVA_OPTS: '-Djava.awt.headless=true', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), ...pack.env,
    CRAFTOV_CONTENT: 'content', CRAFTOV_GAME_CONFIG: 'game.yml', CRAFTOV_MAX_SQUADS: '2', CRAFTOV_WAIT_SECONDS: '2'
  } })
  child.once('close', () => { closed = true })
  child.on('error', error => { failure = error })
  child.stdin.on('error', error => { failure = error })
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', chunk => { log += chunk })
  await wait(() => log.includes(`127.0.0.1:${port} maps=[proving]`), 'isolated proving ground', 45000)
}

async function join (suffix) {
  assert.deepEqual(listener(), [`p${child.pid}`, `n127.0.0.1:${port}`])
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny' })
  clients.add(bot)
  const ready = suffix === 'a' ? pack.attach(bot) : () => true
  if (suffix === 'b') bot._client.once('add_resource_pack', packet => {
    bot._client.write('resource_pack_receive', { uuid: packet.uuid, result: 1 })
  })
  const lines = bot.chatLog = []
  bot.titles = []
  bot.subtitles = []
  bot.durations = []
  bot.sounds = []
  bot.cleared = 0
  bot._client.on('set_title_text', packet => bot.titles.push(pack.text(packet.text)))
  bot._client.on('set_title_subtitle', packet => bot.subtitles.push(pack.text(packet.text)))
  bot._client.on('set_title_time', packet => bot.durations.push(packet))
  bot._client.on('clear_titles', () => bot.cleared++)
  bot._client.on('sound_effect', packet => bot.sounds.push(packet.sound))
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') lines.push(line) })
  bot.once('end', () => clients.delete(bot))
  bot.on('error', error => { failure = error })
  bot.on('kicked', reason => { failure = Error(JSON.stringify(reason)) })
  bot.expect = (text, start = 0) => wait(() => lines.slice(start).find(s => s.includes(text)), `${username} ${text}`)
  bot.ask = (cmd, text) => {
    const start = lines.length
    bot.chat('/cv ' + cmd)
    return bot.expect(text, start)
  }
  await bot.expect('独立测试档案')
  await wait(ready, 'inventory projection')
  assert.match(bot._client.uuid, /^[a-f0-9-]{36}$/i)
  const file = path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')
  bot.profile = () => JSON.parse(fs.readFileSync(file, 'utf8'))
  return bot
}

async function run () {
  await start()
  let a = await join('a')
  const b = await join('b')
  await a.ask('insurance on', '自动投保已开启')
  await Promise.all([a, b].map(p => p.ask('queue proving NORMAL', '行动 #')))
  const before = a.profile()
  assert(before.activeRaid && before.activeRaid === b.profile().activeRaid)
  assert.equal(before.deployment.entryFee, 1000)
  assert(before.deployment.premium > 0)
  const squads = new Set()
  for (const player of [a, b]) {
    const squad = player.chatLog.find(line => line.includes('行动 #')).match(/小队 (\d+)/)[1]
    squads.add(squad)
    assert.deepEqual(player.titles, ['行动开始'])
    assert.deepEqual(player.subtitles, [`试验场 · 常规 · 小队 ${squad}`])
    assert.deepEqual(player.durations, [{ fadeIn: 2, stay: 22, fadeOut: 6 }])
    const summary = player.chatLog.filter(line => line.includes('行动简报'))
    assert.equal(summary.length, 1)
    assert.match(summary[0], /试验场 · 常规 · 1人小队 · 剩余 .*秒 · 本局抽中 1 个撤离点/)
    const packed = player.sounds.filter(s => s.data?.soundName === 'craftov:ui.deploy')
    assert.equal(packed.length, player === a ? 1 : 0)
    // The protocol registry is zero-based. minecraft-data sound IDs are one-based.
    const chime = player.registry.soundsByName['block.note_block.chime'].id - 1
    assert.equal(player.sounds.filter(s => s.soundId === chime).length, player === b ? 1 : 0)
  }
  assert.equal(squads.size, 2)
  console.log('PASS one landing per seat, map, difficulty, timer and distinct squad numbers')
  const clears = b.cleared
  await b.ask('leave confirm', '行动结算')
  await wait(() => b.cleared > clears, 'early settlement clears title')
  assert.equal(b.profile().reports.length, 1)
  a.quit()
  await wait(() => !clients.has(a), 'first connection closed')
  a = await join('a')
  await a.expect('行动 #')
  await sleep(400)
  assert.deepEqual(a.titles, [])
  assert.deepEqual(a.subtitles, [])
  assert(!a.sounds.some(s => s.data?.soundName === 'craftov:ui.deploy'))
  assert.equal(a.chatLog.filter(line => line.includes('行动简报')).length, 0)
  assert.deepEqual(a.profile(), before)
  await a.ask('leave confirm', '行动结算')
  assert.equal(a.profile().reports.length, 1)
  console.log('PASS early exit clears title and returning seat keeps fees without replaying its arrival')
}

async function stop () {
  for (const bot of clients) bot.quit()
  if (child && !closed) {
    child.stdin.end('stop\n')
    for (let i = 0; !closed && i < 600; ++i) await sleep(50)
    assert(closed && child.exitCode === 0, 'clean child shutdown')
  }
  assert(!log.includes(' ERROR '), log.slice(-2000))
  assert.deepEqual(listener(), [])
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
}

for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
run().finally(stop).catch(error => {
  console.error(error, log.slice(-2000))
  process.exitCode = 1
})
