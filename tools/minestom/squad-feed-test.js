// Run after installDist and tools/bot npm ci. Only the temporary game and profiles are writable.
// --graphic runs just the vanilla atlas feed. The default and --relay keep the chat fallback.
// --inf runs a mixed v3 squad with a private notice subscriber and a chat-only teammate.
const assert = require('node:assert/strict')
const { spawn, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const os = require('node:os')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const loot = require('./loot-window')
const root = path.resolve(__dirname, '../..')
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { simplify } = fromBot('prismarine-nbt')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const port = Number(process.env.PORT || 26405)
assert([26405, 26956].includes(port))
const graphic = process.argv.includes('--graphic')
const inf = process.argv.includes('--inf')
if (inf) assert.deepEqual(process.argv.slice(2), ['--inf'], 'Run --inf separately from --graphic and --relay')
const atlas = require('../../platform/minestom/src/main/resources/hud/atlas.json')
const modelPack = require('./model-pack')(port, graphic ? atlas.sha1 : undefined)
assert.equal(modelPack.env.CRAFTOV_PACK_SHA1 === atlas.sha1, graphic, 'wrong atlas negotiation for this scenario')
const tag = 'Feed' + randomBytes(4).toString('hex')
// Keep the distinguishing letter visible even when a HUD row shortens the player name.
const playerName = suffix => graphic ? suffix + tag.slice(-6) : tag + suffix
const online = new Set()
const opened = new WeakSet()
const points = { vault: [104.5, 13.5], safe: [108.5, 13.5], crate: [106.5, 11.5] }
const chip = 'craftov:master_chip'
let cwd, server, interrupted

function fixtures (relay = false) {
  fs.accessSync(path.join(lib, 'minestom.jar'), fs.constants.R_OK)
  cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'craftov-squad-feed-'))
  // Only A starts at the private award threshold. The relay uses a separate local copy.
  const tables = JSON.parse(execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import json, shutil, sys, yaml
root = Path(sys.argv[1])
src = root/'build/world-content'
resources = root/'src/main/resources'
out = Path('content')
(out/'maps').mkdir(parents=True)
base = yaml.safe_load((src/'maps/proving.yml').read_text())
name = base['template']
shutil.copytree(src/'templates'/name, out/'templates'/name)
base.update(id='feed',test=False,ai=[],bosses=[],switches=[],extracts=[base['extracts'][0]])
base['extracts'][0]['seconds'] = 1
base['spawns'] = [dict(group=i,x=106.5,y=65,z=13.5) for i in (1,2)]
base['containers'] = [dict(type=t,x=x,y=65,z=z) for t,(x,z) in json.loads(sys.argv[2]).items()]
overlay = Path('fixture/content')
overlay.mkdir(parents=True)
config = yaml.safe_load((resources/'config.yml').read_text())
config['search']['seconds'].update(RED=0.4,GOLD=0.6)
loot = yaml.safe_load((resources/'loot.yml').read_text())
loot['jackpots'] = {'master_chip':0.0}
for key,count,rarity in [('vault',1,'RED'),('safe',3,'GOLD'),('crate',1,'GOLD')]:
    loot['containers'][key].update(items=[count,count],categories={'COLLECTIBLE':1},rarity={rarity:1})
items = yaml.safe_load((resources/'items.yml').read_text())['items']
if sys.argv[3]=='inf':
    # A stays with the vault. B and the other squad use the isolated team-status test positions.
    base['spawns'] = [base['spawns'][0],dict(group=1,x=13.5,y=65,z=95.5),
                      dict(group=1,x=15.5,y=65,z=96.5),dict(group=2,x=13.5,y=65,z=93.0)]
if sys.argv[3]=='relay':
    # The first three positions are player landings. Keep the last one for the roaming squad.
    base['spawns'] = [dict(group=1,x=x,y=65,z=84.5) for x in (109.5,108.5,110.5)]
    base['spawns'].append(dict(group=1,x=109.5,y=65,z=30.5))
    base['extracts'][0].update(x=109.5,z=89.5,radius=1.5)
    base['containers'] = [dict(type=t,x=109.5,y=65,z=z) for t,z in [('safe',86.5),('crate',82.5)]]
    config['ai'].update({'operator-chance':[1,1,1],'operator-delay-seconds':1,'insertion-grace-ticks':2400})
    loot['jackpots'] = {}
    for key,count in [('safe',2),('crate',1),('parcel',1)]:
        loot['containers'][key].update(items=[count,count],categories={'COLLECTIBLE':1},rarity={'GOLD':1})
    for key,item in items.items():
        if key!='pocket_watch' and item.get('category')=='COLLECTIBLE' and item.get('rarity')=='GOLD':
            item['lootable']=False
    (overlay/'items.yml').write_text(yaml.safe_dump({'items':items},allow_unicode=True))
(out/'maps/feed.yml').write_text(yaml.safe_dump(base,allow_unicode=True))
for key,data in [('config',config),('loot',loot)]:
    (overlay/(key+'.yml')).write_text(yaml.safe_dump(data,allow_unicode=True))
print(json.dumps({k:v['name'] for k,v in items.items()}))
`, root, JSON.stringify(points), relay ? 'relay' : inf ? 'inf' : 'original'], { cwd, encoding: 'utf8' }))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  for (const suffix of relay ? ['X', 'Y', 'Z'] : ['A', 'B', 'C', 'E', 'D', 'L']) {
    const name = playerName(suffix)
    if (suffix === 'Z' || (inf && suffix === 'E')) {
      // Use the existing test kit only for the relay observer or the INF scenario's rival.
      require('./eligible')(cwd, name)
      continue
    }
    const uuid = nameToMcOfflineUUID(name)
    const loadout = {}
    if (suffix === 'A' && !inf) for (let i = 3; i <= 7; i++) loadout[i] = { id: 'tape', amount: 5 }
    const record = { name, uuid, level: 8, money: 150000, receivedStarter: true, tutorialDone: true, briefed: true,
      loadout, stash: [], secure: [], secureTier: 4, taskDay: Math.floor((Date.now() - 14400000) / 86400000),
      tasks: ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 20, progress: 0 })),
      luck: { jackpots: suffix === 'A' ? { master_chip: 1000 } : {} } }
    fs.writeFileSync(path.join(cwd, 'minestom-data/players', uuid + '.json'), JSON.stringify(record), { flag: 'wx' })
  }
  return tables
}

async function wait (check, description, timeout = 15000) {
  const end = Date.now() + timeout
  while (true) {
    if (interrupted || server.error) throw interrupted || server.error
    if (!server.stopping && (server.closed || server.child.exitCode != null)) throw Error('Private server exited')
    const result = check()
    if (result) return result
    if (Date.now() >= end) throw Error(`Timeout waiting for ${description}`)
    await sleep(25)
  }
}

async function start () {
  assert(!server || server.closed)
  const cp = path.join(cwd, 'fixture') + path.delimiter + path.join(lib, '*')
  const child = spawn('java', ['-Djava.awt.headless=true', '-Duser.timezone=UTC', '-cp', cp,
    'net.infnetwork.snowball.craftov.minestom.Server'], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8', TZ: 'UTC',
    ...modelPack.env,
    ...(inf ? require('./spawn-fixture') : {}),
    CRAFTOV_CONTENT: 'content', CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2',
    CRAFTOV_MAX_SQUADS: '2', CRAFTOV_RECONNECT_SECONDS: '5'
  } })
  const run = { child, log: '', stdout: '' }
  server = run
  child.once('close', () => { run.closed = true })
  child.once('error', error => { run.error = error })
  child.stdin.on('error', error => { run.error = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => {
      run.log = (run.log + text).slice(-10000)
      if (stream === child.stdout) run.stdout += text
    })
  }
  await wait(() => run.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=[feed]`)), 'own listener', 45000)
}

async function stop () {
  server.stopping = true
  server.child.stdin.write('stop\n')
  await wait(() => server.closed && !online.size, 'shutdown', 30000)
  assert.equal(server.child.exitCode, 0)
  assert(!server.log.includes(' ERROR '), server.log)
}

function watchFeed (bot) {
  const faces = ['1_28', '1_29', '1_30']
  bot.frames = []
  bot.outside = []
  bot._client.on('action_bar', packet => bot.outside.push(modelPack.text(packet.text)))
  bot._client.on('boss_bar', packet => {
    const id = packet.entityUUID
    if (packet.action === 1) {
      if (bot.board?.id === id) bot.board = null
      return
    }
    if (!packet.title) return
    // A single row can contain several coloured spans with an inherited font.
    const text = {}
    function visit (node, font) {
      if (Array.isArray(node)) return node.forEach(child => visit(child, font))
      if (typeof node === 'string') {
        const face = /^betterhud:hud_craftov_hud_text_(\d+_\d+)_1$/.exec(font)?.[1] || 'other'
        text[face] = (text[face] || '') + node
      } else if (node && typeof node === 'object') {
        visit(node.text ?? node[''], node.font || font)
        visit(node.extra, node.font || font)
      }
    }
    visit(simplify(packet.title))
    const rows = faces.map(face => text[face]).filter(Boolean)
    for (const [face, line] of Object.entries(text)) {
      // The ordinary teammate health rows also show a disconnected member's status.
      if ((face === '1_21' || face === '1_22') && line.endsWith(' 断线')) continue
      if (!faces.includes(face) && /找到|断线|重连/.test(line)) bot.outside.push(line)
    }
    const raid = !!(text['1_14'] && text['2_15'])
    const frame = { id, at: Date.now(), rows, raid }
    if (raid || rows.length) bot.frames.push(frame)
    if (raid) bot.board = frame
    else if (bot.board?.id === id) bot.board = null
  })
}

function watchInf (bot, subscribe) {
  const send = (channel, value) => bot._client.write('custom_payload', {
    channel: 'craftov:' + channel, data: Buffer.from([value])
  })
  bot.noticeCaps = enabled => {
    bot.subscribed = enabled
    send('notice_caps', Number(enabled))
  }
  bot.notices = []
  bot.hudFrames = 0
  bot.renew = true
  bot.stops = 0
  bot._client.on('custom_payload', ({ channel, data }) => {
    try {
      if (channel === 'craftov:hello') {
        assert.deepEqual([...data], [1])
        send('hello', 1)
      } else if (channel === 'craftov:state') {
        bot.phase = data[0]
      } else if (channel === 'craftov:hud_offer') {
        assert.equal(data.length, 1)
        if (data[0] === 0) { bot.stops++; return }
        assert.equal(data[0], 1)
        send('hud_ack', 1)
        send('hud_caps', 2)
        send('condition_caps', 1)
        if (subscribe) bot.noticeCaps(true)
      } else if (channel === 'craftov:hud') {
        assert([2, 3].includes(bot.phase) && !bot.stops, 'HUD outside live raid lease')
        assert(data.length >= 8 && data[0] === 3, 'expected HUD v3')
        bot.down = (data[7] & 1) !== 0
        if (++bot.hudFrames % 4 === 0 && bot.renew) send('hud_ack', 1)
      } else if (channel === 'craftov:notice') {
        assert(bot.subscribed && bot.hudFrames && !bot.down && !bot.stops && [2, 3].includes(bot.phase),
          `${bot.username} unexpected notice`)
        bot.notices.push(Buffer.from(data))
      }
    } catch (error) { server.error ||= error }
  })
}

async function login (suffix) {
  const username = playerName(suffix)
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, auth: 'offline', version: '1.21.11', viewDistance: 'tiny', logErrors: false })
  const ready = modelPack.attach(bot)
  if (graphic || inf) watchFeed(bot)
  if (inf) watchInf(bot, suffix !== 'C')
  online.add(bot)
  bot.lines = []
  bot.on('windowOpen', page => opened.add(page))
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  bot.on('error', error => { bot.failure = error })
  bot.once('end', () => online.delete(bot))
  bot.expect = (text, from = 0) => wait(() => {
    if (bot.failure) throw bot.failure
    assert(online.has(bot), `Disconnected ${username}`)
    return bot.lines.slice(from).find(line => line.includes(text))
  }, username + ' ' + text)
  await bot.expect('独立测试档案')
  await wait(ready, 'negotiated inventory models')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  bot.saved = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json'), 'utf8'))
  return bot
}

const model = item => item?.componentMap.get('item_model')?.data
const windowOf = bot => opened.has(bot.currentWindow) && bot.currentWindow
const cells = bot => windowOf(bot) ? loot.stacks(bot.currentWindow).map(item => [model(item), item.count]) : []

async function close (bot) {
  if (bot.currentWindow) bot.closeWindow(bot.currentWindow)
  await sleep(170)
}

async function search (bot, type, location = points[type]) {
  assert(!bot.currentWindow)
  const [x, z] = location
  const hit = await wait(() => Object.values(bot.entities).find(e => e.name === 'interaction' &&
    Math.hypot(e.position.x - x, e.position.y - 65, e.position.z - z) < 0.1), type + ' hitbox')
  await bot.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  return wait(() => windowOf(bot) && loot.revealed(bot.currentWindow), type + ' inventory')
}

async function walk (bot, targetX, targetZ, radius) {
  const { x, z } = bot.entity.position
  await bot.look(Math.atan2(x - targetX, z - targetZ), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - targetX, bot.entity.position.z - targetZ) < radius, 'walk to target')
  } finally { bot.clearControlStates() }
}

async function extract (bot, x = 106.5, z = 8.5) {
  const mark = bot.lines.length
  await walk(bot, x, z, 1.2)
  await bot.expect('撤离成功', mark)
  return bot.saved()
}

const feed = bot => bot.lines.filter(line => /^队友 .+ (找到了 |已断线|已重连|失去联络|断线后阵亡)/.test(line))
const finds = bot => feed(bot).filter(line => line.includes('找到了'))
function ask (bot, command, text) {
  const mark = bot.lines.length
  bot.chat('/cv ' + command)
  return bot.expect(text, mark)
}
async function take (bot, slot, action, result) {
  const mark = bot.lines.length
  await bot.clickWindow(slot, 0, action)
  await bot.expect(result, mark)
}
async function quit (bot) {
  bot.quit()
  await wait(() => !online.has(bot), 'logout')
}
async function team (a, b, c) {
  for (const mate of [b, c]) {
    await ask(a, 'party invite ' + mate.username, '已发出邀请')
    await ask(mate, 'party accept', '已加入小队')
  }
  await ask(a, 'queue feed NORMAL', '已加入匹配')
}

async function graphicFeed (a, b, c, excluded, raid, item) {
  const viewers = [b, c]
  const [enemy, later] = excluded
  const players = [a, ...viewers, enemy, later]
  await wait(() => players.every(bot => bot.board), 'ordinary graphical raid HUD before any notices')
  const bars = viewers.map(bot => bot.board.id)
  const actor = a.username.slice(0, 4)
  const events = [
    row => row.includes(actor) && row.includes('找到') && row.includes(item.slice(0, 3)),
    row => row.includes(actor) && row.includes('断线'),
    // The departure itself can say 等待重连.
    row => row.includes(actor) && row.includes('重连') && !row.includes('断线')
  ]
  const visible = count => viewers.every((bot, i) => bot.board?.id === bars[i] &&
    bot.board.rows.length === count && events.slice(0, count).every(matches => bot.board.rows.some(matches)))
  assert(visible(0))
  await search(a, 'vault')
  assert.deepEqual(cells(a)[1], [chip, 1])
  assert(visible(0), 'revealing the award announced a pickup')
  await take(a, 1, 1, '已放入安全箱')
  await wait(() => visible(1), 'both teammates see the private award on their existing HUD', 2000)
  await close(a)
  await quit(a)
  await wait(() => visible(2), 'pickup and disconnect on distinct rows', 2000)
  await sleep(250)
  const back = await login('A')
  await back.expect('· feed · 小队')
  assert.equal(back.saved().activeRaid, raid)
  await wait(() => visible(3), 'pickup, disconnect and reconnect together on rows 28–30', 3000)
  await wait(() => visible(0), 'notices expire while both raid HUDs remain live', 6500)

  for (const [i, bot] of viewers.entries()) {
    for (const frame of bot.frames.filter(f => f.rows.length)) {
      assert(frame.raid && frame.id === bars[i], 'feed outside the original raid BossBar')
      assert.equal(events.filter(matches => frame.rows.some(matches)).length, frame.rows.length, JSON.stringify(frame.rows))
    }
    for (const matches of events) {
      const first = bot.frames.findIndex(f => f.rows.some(matches))
      const cleared = bot.frames.find((f, j) => j > first && f.id === bars[i] && !f.rows.some(matches))
      assert(first >= 0 && cleared, `${bot.username} missing notice or expiry frame`)
      const duration = cleared.at - bot.frames[first].at
      assert(duration >= 4400 && duration <= 6100, `${bot.username} notice lasted ${duration} ms`)
    }
  }
  for (const bot of [a, back, ...excluded]) {
    assert(!bot.frames.some(f => f.rows.length), `${bot.username} got a self echo, replay or unrelated notice`)
  }
  for (const bot of [a, back, ...viewers, ...excluded]) {
    if (bot !== a) assert(online.has(bot), `${bot.username} disconnected`)
    assert.deepEqual(feed(bot), [], `${bot.username} got squad chat in atlas mode`)
    assert(!bot.lines.some(line => events.some(matches => matches(line))), `${bot.username} got a duplicate in chat`)
    assert(!bot.outside.some(line => events.some(matches => matches(line))), `${bot.username} got a notice outside rows 28–30`)
  }
  console.log('PASS vanilla atlas rows 28–30, private pickup and reconnect notices, five-second expiry and chat isolation')
  await stop()
}

// Compare the entire payload, including UTF-8 byte lengths, the unclipped sender and no trailing bytes.
function noticeBytes (sender, message, color) {
  const header = Buffer.alloc(6)
  header[0] = 1
  header.writeUIntBE(color, 1, 3)
  header.writeUInt16BE(100, 4)
  const field = text => {
    const bytes = Buffer.from(text, 'utf8')
    assert(bytes.length > 0 && bytes.length <= 255)
    return Buffer.concat([Buffer.from([bytes.length]), bytes])
  }
  return Buffer.concat([header, field(sender), field(message)])
}

async function infFeed (a, b, c, excluded, raid, label) {
  const [enemy, later] = excluded
  // Keep the old connections in the comparison, including senders and non-members.
  const clients = [a, b, c, ...excluded]
  const expectedChat = new Map(), expectedWire = new Map()
  // Also catch a compact HUD summary accidentally copied into ordinary chat.
  const squadChat = bot => bot.lines.filter(line => /找到|已断线|已重连|失去联络|断线后阵亡/.test(line))
  function check () {
    for (const bot of clients) {
      if (bot.failure) throw bot.failure
      assert.deepEqual(bot.notices, expectedWire.get(bot) || [], `${bot.username} notice packets`)
      assert.deepEqual(squadChat(bot), expectedChat.get(bot) || [], `${bot.username} squad chat`)
      assert(!bot.frames.some(frame => frame.rows.length), `${bot.username} duplicate atlas notice`)
      assert(!bot.outside.some(line => /找到|已断线|已重连/.test(line)), `${bot.username} unrelated HUD layer`)
    }
  }
  const frames = async (bot, n = 2) => {
    const target = bot.hudFrames + n
    await wait(() => bot.hudFrames >= target, `${bot.username} live v3 HUD`)
  }
  async function event (actor, [message, color, chat], subscriber, fallback) {
    const line = `队友 ${actor.username} ${chat}`
    if (subscriber) {
      const bytes = noticeBytes(actor.username, message, color)
      expectedWire.set(subscriber, [...(expectedWire.get(subscriber) || []), bytes])
    }
    for (const viewer of fallback) expectedChat.set(viewer, [...(expectedChat.get(viewer) || []), line])
    await wait(() => (!subscriber || subscriber.notices.length >= expectedWire.get(subscriber).length) &&
      fallback.every(viewer => squadChat(viewer).length >= expectedChat.get(viewer).length), line, 2500)
    check()
  }
  async function reconnect (suffix) {
    const bot = await login(suffix)
    clients.push(bot)
    await bot.expect('· feed · 小队')
    assert.equal(bot.saved().activeRaid, raid)
    await frames(bot)
    return bot
  }
  const away = ['已断线', 0xf2c94c, '已断线，等待重连']
  const home = ['已重连', 0x7fd1ae, '已重连，返回行动']
  const found = (id, color) => [`找到${label(id)}`, color, `找到了 ${label(id)}`]

  await Promise.all([a, b, c, enemy, later].map(bot => frames(bot, 4)))
  await search(a, 'vault')
  const [shared, personal] = cells(a)
  assert.deepEqual(personal, [chip, 1])
  await frames(b, 1)
  check()
  await take(a, 1, 1, '已放入安全箱')
  await event(a, found(chip, 0xff4d4d), b, [c])
  await close(a)
  await quit(a)
  await event(a, away, b, [c])
  a = await reconnect('A')
  await event(a, home, b, [c])
  console.log('PASS private find, disconnect and return exactly once on notice v1 and old v3 chat')

  b.noticeCaps(false)
  await frames(b)
  await quit(a)
  await event(a, away, null, [b, c])
  b.noticeCaps(true)
  await frames(b)
  a = await reconnect('A')
  await event(a, home, b, [c])
  console.log('PASS notice opt-out and re-enable without interrupting v3')

  // Expire only A's lease. B disconnects while subscribed and misses a real pickup.
  a.renew = false
  await wait(() => a.stops === 1, 'A HUD lease expiry')
  await quit(b)
  await event(b, away, null, [a, c])
  await search(a, 'crate')
  const gold = cells(a)[0][0]
  await take(a, 0, 0, '已放入行动背包')
  await event(a, found(gold, 0xffc23d), null, [c])
  await close(a)
  b = await reconnect('B')
  await event(b, home, null, [a, c])
  assert.deepEqual(b.notices, [])
  console.log('PASS expired lease falls back to chat, no missed notices replayed to the returning subscriber')

  await search(a, 'vault')
  assert.deepEqual(cells(a), [shared])
  await take(a, 0, 0, '已放入行动背包')
  await event(a, found(shared[0], 0xff4d4d), b, [c])
  await close(a)

  // As in raid-team-status-test, exercise a real down and stop at the first confirmed HUD flag.
  await wait(() => b.hudFrames >= 10 && enemy.entities[b.entity.id], 'B back in play after rejoin protection')
  for (let i = 0; i < 10 && !b.down; i++) {
    const target = enemy.entities[b.entity.id]
    await enemy.lookAt(target.position.offset(0, 1.3, 0), true)
    await sleep(110)
    if (!b.down) enemy.attack(target)
    await frames(b, 2)
  }
  assert(b.down, 'expected DOWN on the subscribed v3 connection')
  await quit(a)
  await event(a, away, null, [b, c])
  await Promise.all([b, c, enemy, later].map(bot => frames(bot)))
  assert(b.down && [b, c, enemy, later].every(bot => !bot.stops))
  assert([b, c, ...excluded].every(bot => online.has(bot)))
  check()
  console.log('PASS downed subscriber receives chat, no echoes or leaks to opponents, another raid or lobby')
  await stop()
}

async function exercise () {
  const names = fixtures()
  const label = id => names[id.replace(/^craftov:/, '')]
  await start()
  const [a, b, c, enemy, later, lobby] = await Promise.all(['A', 'B', 'C', 'E', 'D', 'L'].map(login))
  await team(a, b, c)
  await ask(enemy, 'queue feed NORMAL', '已加入匹配')
  for (const client of [a, b, c, enemy]) await client.expect('· feed · 小队')
  const raid = a.saved().activeRaid
  assert(raid && [b, c, enemy].every(bot => bot.saved().activeRaid === raid))
  await ask(later, 'queue feed NORMAL', '· feed · 小队')
  assert.notEqual(later.saved().activeRaid, raid)
  const excluded = [enemy, later, lobby]
  if (inf) return infFeed(a, b, c, excluded, raid, label)
  if (graphic) return graphicFeed(a, b, c, excluded, raid, label(chip))
  const quiet = () => {
    for (const bot of excluded) {
      assert(online.has(bot))
      assert.deepEqual(feed(bot), [], bot.username + ' received private notices')
    }
  }
  for (const client of online) assert.deepEqual(feed(client), [])
  const previous = await search(a, 'vault')
  const [shared, personal] = cells(a)
  assert.deepEqual(personal, [chip, 1])
  await search(b, 'vault')
  assert.deepEqual(cells(b), [shared])
  await take(a, 1, 0, '没有合适的空位')
  const fresh = await wait(() => windowOf(a) && a.currentWindow !== previous && a.currentWindow, 'rejected pickup redraw')
  assert.deepEqual(finds(b), [])
  assert.deepEqual(finds(c), [])
  await take(a, 1, 1, '已放入安全箱')
  const own = `队友 ${a.username} 找到了 ${label(chip)}`
  await Promise.all([b.expect(own), c.expect(own)])
  a._client.write('window_click', { windowId: fresh.id, stateId: 0, slot: 1, mouseButton: 0, mode: 1,
    changedSlots: [], cursorItem: null })
  await close(a)
  await search(a, 'vault')
  assert.deepEqual(cells(a), [shared])
  assert.deepEqual(finds(a), [])
  assert.deepEqual(finds(b), [own])
  assert.deepEqual(finds(c), [own])
  await take(b, 0, 0, '已放入行动背包')
  const red = `队友 ${b.username} 找到了 ${label(shared[0])}`
  await Promise.all([a.expect(red), c.expect(red)])
  await wait(() => !a.currentWindow && !b.currentWindow, 'both vault windows closed')
  assert.deepEqual(finds(a), [red])
  assert.deepEqual(finds(b), [own])
  assert.deepEqual(finds(c), [own, red])
  quiet()
  console.log('PASS reveal and rejection silent, direct private award and shared rare pickup sent once to the other two seats')

  const before = await search(b, 'safe')
  const items = cells(b).map(([key]) => label(key))
  assert.equal(items.length, 3)
  assert.deepEqual(finds(a), [red])
  // Move the previous find into another box. The recipient must not discover it again.
  const deposit = b.lines.length
  b._client.write('window_click', { windowId: before.id, stateId: 0, slot: before.inventoryStart + 30,
    mouseButton: 0, mode: 1, changedSlots: [], cursorItem: null })
  await b.expect('已放入共享箱', deposit)
  await search(c, 'safe')
  assert.deepEqual(cells(c)[3], shared)
  await take(c, 3, 0, '已放入行动背包')
  await close(c)
  const page = await wait(() => windowOf(b) && cells(b).length === 3 && b.currentWindow, 'handoff taken')
  assert.deepEqual(finds(a), [red])
  assert.deepEqual(finds(b), [own])
  console.log('PASS re-deposited rare item taken by another member without a new notice')
  const all = page.slots.slice(0, page.inventoryStart).findIndex(slot => model(slot) === 'craftov:ui/info_take_all')
  assert(all >= 3)
  await take(b, all, 0, '已放入行动背包')
  const batch = `队友 ${b.username} 找到了 ${[...new Set(items)].join('、')}`
  await Promise.all([a.expect(batch), c.expect(batch)])
  await wait(() => !b.currentWindow, 'empty batch')
  assert.deepEqual(finds(a), [red, batch])
  assert.deepEqual(finds(b), [own])
  assert.deepEqual(finds(c), [own, red, batch])
  quiet()
  console.log('PASS three successful gold stacks produced one batch line without a self echo')

  await quit(b)
  const away = `队友 ${b.username} 已断线，等待重连`
  await Promise.all([a.expect(away), c.expect(away)])
  await sleep(250)
  const back = await login('B')
  await back.expect('· feed · 小队')
  assert.equal(back.saved().activeRaid, raid)
  const home = `队友 ${b.username} 已重连，返回行动`
  await Promise.all([a.expect(home), c.expect(home)])
  assert.deepEqual(feed(back), [])
  assert.deepEqual(feed(a), [red, batch, away, home])
  assert.deepEqual(feed(c), [own, red, batch, away, home])
  quiet()
  console.log('PASS same-seat reconnect emits one departure and one successful return, no replay to the owner')

  await ask(c, 'leave confirm', '已放弃本次行动')
  await wait(() => !c.saved().activeRaid, 'former member settled')
  await sleep(350)
  await ask(c, 'status', '大厅')
  await quit(c)
  await sleep(350)
  const replacement = await login('C')
  await ask(replacement, 'queue feed NORMAL', '· feed · 小队')
  assert.equal(replacement._client.uuid, c._client.uuid)
  assert.notEqual(replacement.saved().activeRaid, raid)
  excluded.push(replacement)
  await search(back, 'crate')
  const last = `队友 ${b.username} 找到了 ${label(cells(back)[0][0])}`
  await take(back, 0, 0, '已放入行动背包')
  await wait(() => feed(a).length === 5, 'last pickup')
  assert.deepEqual(feed(a), [red, batch, away, home, last])
  await quit(back)
  const lost = `队友 ${b.username} 失去联络`
  await a.expect(lost)
  assert(!back.saved().activeRaid)
  assert.match(back.saved().reports[0].outcome, /断线超时/)
  assert.deepEqual(feed(a), [red, batch, away, home, last, away, lost])
  assert.deepEqual(feed(c), [own, red, batch, away, home])
  quiet()
  const saved = await extract(a)
  assert.equal(saved.secure.length, 1)
  assert.equal(saved.secure[0].id, 'master_chip')
  assert(saved.secure[0].uid)
  assert.equal(saved.luck.jackpots.master_chip, 0)
  assert.equal(saved.luck.quota, 0)
  assert.equal(saved.tasks[0].progress, 1)
  assert.equal(saved.reports[0].profit, 1800000)
  assert.equal(saved.stats.extracted_value, 1800000)
  assert.deepEqual(feed(a), [red, batch, away, home, last, away, lost])
  assert.deepEqual(feed(c), [own, red, batch, away, home])
  quiet()
  console.log('PASS committed timeout and isolation including the former member in a later raid, unchanged UID, profit and task counts')
  await stop()
}

async function relay () {
  const names = fixtures(true)
  await start()
  const [a, b, c] = await Promise.all(['X', 'Y', 'Z'].map(login))
  await team(a, b, c)
  for (const client of [a, b, c]) await client.expect('· feed · 小队')
  const watch = ['craftov:pocket_watch', 1]
  const first = `队友 ${a.username} 找到了 ${names.pocket_watch}`
  const next = `队友 ${b.username} 找到了 ${names.pocket_watch}`
  await search(a, 'source', [109.5, 86.5])
  assert.deepEqual(cells(a), [watch, watch])
  await take(a, 0, 0, '已放入行动背包')
  await wait(() => cells(a).length === 1, 'one watch left')
  await take(a, 0, 0, '已放入行动背包')
  await wait(() => !a.currentWindow && finds(c).length === 2, 'two independent finds')
  assert.deepEqual(finds(c), [first, first])
  const handoff = await search(a, 'handoff', [109.5, 82.5])
  await take(a, handoff.inventoryStart + 30, 1, '已放入共享箱')
  await close(a)
  await ask(a, 'leave confirm', '已放弃本次行动')
  await search(b, 'player remains', [109.5, 84.5])
  assert.deepEqual(cells(b), [watch])
  await take(b, 0, 0, '已放入行动背包')
  await wait(() => !b.currentWindow, 'empty player remains')
  await search(b, 'handoff', [109.5, 82.5])
  assert.deepEqual(cells(b), [watch, watch])
  assert.deepEqual(finds(c), [first, first])
  console.log('PASS third teammate saw both original gold finds and no repeat after player loss and recovery')

  // The same NPC takes a fresh roll and a deposit. Its own parcel adds a third identical watch.
  const watching = b.lines.length
  await wait(() => !b.currentWindow && b.lines.slice(watching).includes('箱子已空。'), 'NPC collected both records', 55000)
  const leader = await wait(() => Object.values(c.entities).find(e => e.name === 'drowned' &&
    JSON.stringify(e.metadata[2])?.includes('-1')), 'NPC leader')
  const { x, z } = leader.position
  await walk(c, x, z, 1.6)
  for (let i = 0; i < 12 && c.entities[leader.id]; i++) {
    await c.lookAt(leader.position.offset(0, 1.3, 0), true)
    await sleep(120)
    c.attack(leader)
    await sleep(480)
  }
  await c.expect('已击败敌方守卫。')
  await walk(b, x, z, 1.6)
  await search(b, 'NPC remains', [x, z])
  const slots = cells(b).flatMap(([id], i) => id === watch[0] ? [i] : [])
  assert.equal(slots.length, 3)
  // Carried records are appended after native drops. Equal-value picks preserve crate order.
  for (const [index, slot] of slots.reverse().entries()) {
    const before = cells(b).length
    await take(b, slot, 0, '已放入行动背包')
    await wait(() => cells(b).length === before - 1, 'NPC remains redraw')
    await ask(c, 'status', '· feed · 小队')
    assert.deepEqual(finds(c), [first, first, ...Array(index).fill(next)])
  }
  await close(b)
  const saved = await extract(b, 109.5, 89.5)
  const held = [...Object.values(saved.loadout), ...saved.stash, ...saved.secure, ...saved.mailbox]
    .filter(item => item.id === 'pocket_watch')
  assert.equal(held.length, 4)
  assert(held.every(item => item.amount === 1 && !item.uid))
  assert.equal(saved.reports[0].profit, 4 * 75000)
  assert.equal(saved.stats.extracted_value, 4 * 75000)
  assert.deepEqual(finds(b), [first, first])
  assert.deepEqual(finds(a), [])
  assert.deepEqual(finds(c), [first, first, next, next])
  console.log('PASS scavenged handoff silent, fresh NPC and map rolls announced separately, four UID-less watches extracted')
  await stop()
}

async function run () {
  if (graphic || inf) return exercise()
  if (process.argv.includes('--relay')) return relay()
  await exercise()
  fs.rmSync(cwd, { recursive: true, force: true })
  await relay()
}

for (const sig of ['SIGINT', 'SIGTERM']) process.on(sig, () => { interrupted = Error(sig) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...online].map(bot => [bot.lines.slice(-8), cells(bot)]), server?.log.slice(-3200))
}).finally(async () => {
  for (const bot of online) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
