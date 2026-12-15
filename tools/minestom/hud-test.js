// node tools/minestom/hud-test.js [--exported] after installDist and pack.py.
// --exported uses build/world-content. Without it, walk the small practice map.
// Mineflayer checks packets and simulates pack replies. It does not render the fonts.
const assert = require('node:assert/strict')
const { spawn } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const os = require('node:os')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { simplify } = fromBot('prismarine-nbt')
const { javaGlyphs } = require('./perf/graphic-title')
const atlas = require('../../platform/minestom/src/main/resources/hud/atlas.json')
const parser = fromBot('minecraft-protocol').createDeserializer({ version: '1.21.11', state: 'play', isServer: false })
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const pack = path.join(root, 'build/minestom/pack/craftov.zip')
const exported = process.argv.includes('--exported')
const maps = path.join(root, 'build/world-content')
const prefix = 'h' + randomBytes(2).toString('hex')
const clients = new Set()
const port = Number(process.env.PORT || 26193)
let child, cwd, failure, closed, stopping
let log = ''

async function wait (check, what, timeout = 15000) {
  const until = Date.now() + timeout
  while (true) {
    if (failure) throw failure
    if (closed && !stopping) throw Error('Minestom exited unexpectedly')
    if (check()) return
    if (Date.now() >= until) throw Error(`Timeout waiting for ${what}`)
    await sleep(40)
  }
}

function plain (tag) {
  if (typeof tag === 'string') return tag
  if (!tag) return ''
  if (Array.isArray(tag)) return tag.map(plain).join('')
  if (typeof tag.type === 'string' && 'value' in tag) return plain(tag.value)
  return plain(tag.text) + plain(tag['']) + plain(tag.extra)
}

// Both suites inspect the same wire representation. Never combine labels and
// images from different titles, or mistake another font's private glyph for a bar.
const fills = new Map()
for (const kind of ['extract', 'downed', 'med']) {
  for (let step = 1; step <= 32; step++) fills.set(atlas.images[`${kind}_bar_left_32_${step}`][0], { kind, step })
}
assert.equal(fills.size, 96)

function clockFrame (raw) {
  const title = simplify(parser.parsePacketBuffer(javaGlyphs(raw)).data.params.title)
  const frame = { label: '', info: false, compass: false, track: false }
  function visit (node, font) {
    if (Array.isArray(node)) {
      for (const child of node) visit(child, font)
    } else if (typeof node === 'string') {
      if (font === 'betterhud:hud_craftov_hud_text_1_56_1' || font === 'betterhud:hud_craftov_hud_text_1_58_1' ||
          font === 'betterhud:hud_craftov_hud_text_2_57_1') frame.label += node
      if (font === 'betterhud:compass_craftov_compass') frame.compass = true
      if (font !== 'betterhud:hud_craftov_hud_image') return
      for (const char of node) {
        const code = char.codePointAt(0)
        frame.info ||= code === atlas.images.panel_info[0]
        if (code === atlas.images.progress_empty[0]) frame.track = 'exit'
        if (code === atlas.images.progress_empty_2[0]) frame.track = 'vitals'
        const fill = fills.get(code)
        if (!fill) continue
        assert(!frame.kind, `overlapping action bars: ${frame.kind}, ${fill.kind}`)
        Object.assign(frame, fill)
      }
    } else if (node && typeof node === 'object') {
      visit(node.text ?? node[''], node.font || font)
      visit(node.extra, node.font || font)
    }
  }
  visit(title)
  if (frame.kind) {
    assert.equal(frame.track, frame.kind === 'extract' ? 'exit' : 'vitals', `wrong background for ${frame.kind}`)
    assert.match(frame.label, /\d+\.\d秒/, 'missing action countdown')
  }
  return frame
}

function watchClocks (bot, fail) {
  const live = new Map(), titles = [], strips = []
  bot._client.on('packet', (packet, meta, raw) => {
    if (meta.name === 'action_bar') strips.push(plain(packet.text))
    if (meta.name !== 'boss_bar') return
    const id = packet.entityUUID
    if (packet.action === 1) return live.delete(id)
    if (!packet.title) return
    try {
      assert(packet.action === 0 || live.has(id), 'title outside live BossBar lifetime')
      const frame = { id, text: plain(packet.title), ...clockFrame(raw) }
      live.set(id, frame)
      titles.push(frame)
    } catch (error) { fail(error) }
  })
  return { titles, strips, live, get current () { return live.size === 1 ? live.values().next().value : null } }
}

module.exports = { watchClocks }

async function login (suffix, status) {
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
  clients.add(bot)
  bot.clock = watchClocks(bot, error => { failure ||= error })
  bot.hud = { top: '', bottom: '', added: 0, removed: 0, bars: new Set(), events: [] }
  const hud = bot.hud
  const lines = []
  bot.on('error', error => { failure = error })
  bot.on('kicked', reason => { failure = Error(`${username} kicked: ${JSON.stringify(reason)}`) })
  bot.once('end', () => clients.delete(bot))
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') lines.push(line) })
  bot._client.on('add_resource_pack', ({ uuid }) => {
    bot.reply = result => bot._client.write('resource_pack_receive', { uuid, result })
    bot.reply(status)
  })
  bot._client.on('boss_bar', p => {
    if (p.action === 0) { hud.added++; hud.bars.add(p.entityUUID) }
    if (p.action === 1) { hud.removed++; hud.bars.delete(p.entityUUID); hud.top = '' }
    if (p.title) { hud.top = plain(p.title); hud.title = JSON.stringify(p.title) }
    if (p.health != null) hud.progress = p.health
    hud.events.push(hud.top)
  })
  bot._client.on('action_bar', p => {
    hud.bottom = plain(p.text)
    hud.strip = JSON.stringify(p.text)
    hud.events.push(hud.bottom)
  })
  bot.ask = (cmd, text) => {
    const from = lines.length
    bot.chat(cmd)
    return wait(() => lines.slice(from).some(line => line.includes(text)), `${username} ${text}`)
  }
  await wait(() => bot.reply && lines.some(line => line.includes('独立测试档案')), `login ${username}`)
  return bot
}

async function cleared (bot, hangar = false) {
  const hud = bot.hud
  if (hangar) await wait(() => hud.top.includes('大厅 · 干员'), 'personal panel restored in the hangar')
  assert.equal(hud.added, hangar ? 2 : 1)
  assert.equal(hud.removed, 1)
  assert.equal(hud.bars.size, hangar ? 1 : 0)
  if (hangar) {
    assert(hud.top.includes('战备值'))
    assert(!hud.title.includes('compass_craftov_compass'))
  } else assert.equal(hud.top, '')
  assert.equal(hud.bottom, '')
  const index = hud.events.length
  await sleep(550)
  assert(hud.events.slice(index).every(line => !line || (hangar && line.includes('大厅 · 干员'))),
    'raid HUD reappeared after returning home')
  assert([...bot.clock.live.values()].every(frame => !frame.track && !frame.kind), 'action clock survived settlement')
}

async function walkTo (bot, z) {
  const pos = bot.entity.position
  await bot.look(Math.atan2(pos.x - 8.5, pos.z - z), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - 8.5, bot.entity.position.z - z) < 1.2, `walk to z=${z}`)
  } finally { bot.clearControlStates() }
}

async function extraction (bot) {
  const mark = bot.clock.titles.length
  await walkTo(bot, 8.5)
  await wait(() => {
    const frame = bot.clock.current
    return frame?.kind === 'extract' && frame.label.includes('撤离中') && bot.hud.top.includes('撤离中') &&
      bot.hud.progress > 0 && bot.hud.progress < 1 && bot.clock.titles.slice(mark).some(prior =>
        prior.id === frame.id && prior.kind === 'extract' && prior.step < frame.step)
  }, 'advancing graphic extraction clock and native progress')
}

async function exercise () {
  const a = await login('a', 3) // accepted, still loading
  const b = await login('b', 1) // declined
  const c = await login('c', 1)
  await a.ask(`/party invite ${b.username}`, '已发出邀请')
  await b.ask('/party accept', '已加入小队')
  const queue = `/cv queue ${exported ? 'rustport' : 'proving'} NORMAL`
  await a.ask(queue, '已加入匹配')
  await c.ask(queue, '已加入匹配')
  await wait(() => [a, b, c].every(p => p.hud.top && p.hud.bottom), 'all HUDs', 45000)
  await wait(() => a.hud.bottom.includes(b.username) && b.hud.bottom.includes(a.username), 'both squad members arrived')
  assert(!a.hud.bottom.includes(c.username) && !c.hud.bottom.includes(a.username))
  assert.match(c.hud.bottom, /小队 2  单人/)
  assert.match(a.hud.bottom, /X -?\d+  Y -?\d+  Z -?\d+  ·  小队 1/)
  assert.match(a.hud.top, exported ? /锈港.*\d+:\d+.*北门检查站.*\d+米/ : /试验场.*\d+:\d+.*常驻撤离点.*5米/)
  for (const p of [a, b]) assert.doesNotMatch(p.hud.title + p.hud.strip, /craftov:|betterhud:/)
  const initialClock = a.hud.top.match(/\d+:\d+/)[0]
  a.reply(4) // downloaded
  await sleep(350)
  assert.doesNotMatch(a.hud.title + a.hud.strip, /craftov:|betterhud:/)
  a.reply(0) // successfully loaded
  await wait(() => a.hud.title.includes('betterhud:hud_craftov_hud_image') && !a.hud.bottom, 'first-row graphic HUD')
  assert(a.hud.title.includes('betterhud:compass_craftov_compass'))
  assert(a.hud.title.includes('betterhud:hud_craftov_hud_text_2_15_1'))
  assert.equal(a.hud.bars.size, 1)
  assert(!a.hud.top.includes(c.username))
  await wait(() => !a.hud.top.includes(initialClock) && a.hud.progress < 1, 'clock and progress movement')
  assert.match(a.hud.top, /[↑↗→↘↓↙←↖]/)
  assert.doesNotMatch(b.hud.title + b.hud.strip, /craftov:|betterhud:/)
  console.log('PASS fonts, fallback, position and squad privacy', a.hud.top, a.hud.bottom)
  b.quit()
  await wait(() => !clients.has(b) && a.hud.top.includes(`${b.username} 断线`), 'disconnected mate')
  const next = await login('b', 1)
  await wait(() => next.hud.top && a.hud.top.includes(`${b.username} `) && !a.hud.top.includes('断线'), 'reconnected mate')
  await next.ask('/cv leave confirm', '已放弃')
  await cleared(next)
  await wait(() => !a.hud.top.includes(b.username) && a.hud.top.includes('撤离'), 'squad departure')
  await c.ask('/cv leave confirm', '已放弃')
  await cleared(c)
  console.log('PASS reconnect and immediate HUD removal on surrender')
  if (exported) {
    await a.ask('/cv leave confirm', '已放弃')
  } else {
    // Mineflayer yaw 0 looks north, toward the practice exit.
    await a.look(Math.PI, 0, true)
    await wait(() => a.hud.top.includes('↓ 后方'), 'turn away from exit')
    await a.look(0, 0, true)
    await wait(() => a.hud.top.includes('↑ 前方'), 'face exit')
    await extraction(a)
    await walkTo(a, 13.5)
    await wait(() => {
      const frame = a.clock.current
      return frame?.compass && frame.info && !frame.kind && !frame.track && !frame.label && !frame.text.includes('撤离中')
    }, 'leaving the exit clears the clock but keeps navigation')
    assert.equal(a.hud.removed, 0)
    const restart = a.hud.events.length
    await extraction(a)
    await wait(() => a.hud.removed, 'extraction finished')
    assert(a.hud.events.slice(restart).some(line => line.includes('撤离中 1秒')))
    await a.ask('/cv status', '大厅')
  }
  await cleared(a, exported)
  console.log('PASS', exported ? 'published map labels' : 'turning, timed extraction and return to lobby')
}

async function run () {
  assert([26193, 26954].includes(port))
  fs.accessSync(launcher, fs.constants.X_OK)
  fs.accessSync(pack, fs.constants.R_OK)
  assert.equal(require('node:crypto').createHash('sha1').update(fs.readFileSync(pack)).digest('hex'), atlas.sha1)
  if (exported) fs.accessSync(path.join(maps, 'maps/rustport.yml'), fs.constants.R_OK)
  cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'craftov-hud-'))
  child = spawn(launcher, [], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', TMPDIR: cwd, HOME: cwd,
    ...require('./spawn-fixture'), CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '10',
    CRAFTOV_CONTENT: exported ? maps : 'content', CRAFTOV_PACK_FILE: pack, CRAFTOV_PACK_PORT: String(port + 1)
  } })
  child.once('close', () => { closed = true })
  child.on('error', error => { failure = error })
  child.stdin.on('error', error => { failure = error })
  let stdout = ''
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', data => {
      log = (log + data).slice(-4000)
      if (stream === child.stdout) stdout += data
    })
  }
  await wait(() => stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`)), 'own server', 45000)
  await exercise()
  for (const bot of clients) bot.quit()
  await wait(() => !clients.size, 'logout')
  stopping = true
  child.stdin.write('stop\n')
  await wait(() => closed, 'stop', 30000)
  assert.equal(child.exitCode, 0)
}

if (require.main === module) {
  for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { failure = Error(signal) })
  run().catch(error => {
    process.exitCode = 1
    console.error(error, [...clients].map(p => [p.username, p.hud.top, p.hud.bottom, p.clock.current]), log)
  }).finally(async () => {
    for (const bot of clients) bot.quit()
    if (child && !closed) {
      if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
      await new Promise(resolve => child.once('close', resolve))
    }
    if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
  })
}
