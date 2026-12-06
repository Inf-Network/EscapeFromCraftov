// The kill replay shows the victim's knock-down, a revive and the death itself (issue #200).
//
//   PORT=25565 RCON_PORT=25575 RCON_PASSWORD=craftov-local node replaydowned.js [down] [revive]
//
// Both scenarios put three bots on the proving ground, A alone and B and C in one squad, in spawn
// bay 1 (A 4 blocks west of B, C 2 blocks north of B), and read the kill replay B is shown: the
// pose each stand-in is sent (entity metadata: 0 standing, 3 crawling, 5 crouching) and when, and
// whether it is sent a health of 0 (the client's death fall, sent to B alone).
// down    B is knocked down (C is still up), crawls a little and is finished off by A. B's stand-in
//         stands, crawls from about when B went down in the clip, and falls dead after the clip's
//         last frame; A's and C's only stand and never die. B's body, there since the death, is
//         taken out of B's view for the replay and comes back after it.
// revive  B is knocked down, C revives it (holding right click on B for the five seconds), and the
//         moment B is up A shoots it down again and finishes it. B's stand-in crawls, kneels as it
//         gets up, stands, crawls again and falls dead, in that order; C's crouches over B for the
//         revive (with no Shift held: the server holds that crouch) and stands up after it; A's only
//         stands.
//
// Without arguments both run. Needs a local test server (server/setup.sh --local) with RCON on. The
// bots are made op so they can queue for the proving ground. The exit code is the number of failed
// checks.
//
// Server config (tools/bot/suite.js sets it for its run): match.wait-seconds 6, cinematic.enabled
// false, events.per-raid 0, ai.count-multiplier 0, ai.operator-chance [0, 0, 0].
// Ports and folders come from env.js: PORT, RCON_PORT, RCON_PASSWORD, SERVER_DIR.
const mineflayer = require('mineflayer')
const rconRaw = require('./rcon')
const env = require('./env')

const PORT = env.PORT
const RCON = env.RCON
const rcon = cmd => rconRaw(cmd, RCON).then(s => s.replace(/§./g, ''))
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
const strip = s => s.replace(/§x(§[0-9a-f]){6}/gi, '').replace(/§./g, '')
const run = Math.random().toString(36).slice(2, 6)
const t0 = Date.now()
const log = (...a) => console.log(`[${((Date.now() - t0) / 1000).toFixed(1)}s]`, ...a.map(x => typeof x === 'string' ? x : JSON.stringify(x)))
const DATA = require('minecraft-data')('1.21.11')
const MANNEQUIN = DATA.entitiesByName.mannequin.id
const POSE = DATA.entitiesByName.mannequin.metadataKeys.indexOf('pose')
const PLAYER_POSE = DATA.entitiesByName.player.metadataKeys.indexOf('pose')
const HEALTH = DATA.entitiesByName.mannequin.metadataKeys.indexOf('health')
const CUSTOM_NAME = DATA.entitiesByName.mannequin.metadataKeys.indexOf('custom_name')
const STANDING = 0
const CRAWLING = 3
const CROUCHING = 5
const NAMES = { [STANDING]: 'stand', [CRAWLING]: 'crawl', [CROUCHING]: 'crouch' }

// Spawn bay 1 of the proving ground: x, z and yaw.
// B faces south, so a crawling B lies side-on to A: a crawl seen end-on is a small target.
const AT = { A: [18.5, 90.5, -90], B: [22.5, 90.5, 0], C: [22.5, 88.5, 90] }
// The clip is the last six seconds, the last one played at half speed (ReplayService).
const CLIP = 6000

const failures = []
const ours = [] // raid ids this run started, ended at the end
let round = 0 // each scenario's bots get new names: a dead one rejoining would be put back as a spectator
function check (label, ok, detail = '') {
  if (!ok) failures.push(label)
  log(`${ok ? 'PASS' : 'FAIL'} ${label}${detail ? ' :: ' + (typeof detail === 'string' ? detail : JSON.stringify(detail)) : ''}`)
}

function make (tag) {
  const name = `rd${run}${round}${tag}`
  const bot = mineflayer.createBot({ host: '127.0.0.1', port: PORT, username: name, version: '1.21.11', auth: 'offline' })
  bot.titles = []
  bot.mannequins = new Map() // entity id -> its first spawn for this bot: { at, x, z }
  bot.spawns = [] // every mannequin spawn: { at, entityId }
  bot.removals = [] // every entity removal: { at, entityId }
  bot.poses = [] // mannequin poses: { at, entityId, pose }
  bot.names = new Map() // mannequin entity id -> its (hidden) custom name, as JSON
  bot.deaths = [] // mannequin health of 0 or a death event: { at, entityId }
  bot.deadAt = null // when this bot became a spectator (died)
  bot.worldName = ''
  const track = p => { if (p.worldState && p.worldState.name) bot.worldName = p.worldState.name.replace(/^minecraft:/, '') }
  bot._client.on('login', track)
  bot._client.on('respawn', track)
  bot._client.on('add_resource_pack', p => { for (const r of [3, 4, 0]) bot._client.write('resource_pack_receive', { uuid: p.uuid, result: r }) })
  bot._client.on('spawn_entity', p => {
    if (p.type !== MANNEQUIN) return
    if (!bot.mannequins.has(p.entityId)) bot.mannequins.set(p.entityId, { at: Date.now(), x: p.x, z: p.z })
    bot.spawns.push({ at: Date.now(), entityId: p.entityId })
  })
  bot._client.on('entity_destroy', p => { for (const id of p.entityIds || []) bot.removals.push({ at: Date.now(), entityId: id }) })
  bot._client.on('entity_metadata', p => {
    if (!bot.mannequins.has(p.entityId)) return
    for (const m of p.metadata || []) {
      if (m.key === POSE) bot.poses.push({ at: Date.now(), entityId: p.entityId, pose: m.value })
      if (m.key === CUSTOM_NAME) bot.names.set(p.entityId, JSON.stringify(m.value))
      if (m.key === HEALTH && m.value <= 0) bot.deaths.push({ at: Date.now(), entityId: p.entityId })
    }
  })
  bot._client.on('entity_status', p => {
    // Entity event 3, a living entity's death, does the same on the client.
    if (bot.mannequins.has(p.entityId) && p.entityStatus === 3) bot.deaths.push({ at: Date.now(), entityId: p.entityId })
  })
  bot.on('game', () => { if (bot.game.gameMode === 'spectator' && bot.deadAt === null) bot.deadAt = Date.now() })
  bot.on('title', t => bot.titles.push({ at: Date.now(), text: strip(JSON.stringify(t)) }))
  bot.on('kicked', r => log(tag, 'KICKED', JSON.stringify(r)))
  bot.on('error', e => log(tag, 'ERROR', e.message))
  return new Promise(resolve => bot.once('spawn', () => resolve(bot)))
}

async function waitFor (pred, ms, step = 200) {
  const end = Date.now() + ms
  while (Date.now() < end) { if (await pred()) return true; await sleep(step) }
  return false
}

const inRaid = bot => bot.worldName.startsWith('craftov_raid_') && bot.game.gameMode === 'adventure'
const id = item => { const m = JSON.stringify(item && item.components || '').match(/craftov:([a-z0-9_/]+)/); return m ? m[1] : null }
const titleAt = (bot, text, since = 0) => { const t = bot.titles.find(t => t.at >= since && t.text.includes(text)); return t ? t.at : null }
const lastTitles = bot => bot.titles.slice(-3).map(t => (t.text.match(/"value":"([^"]+)"\}\}?$/) || [])[1] || t.text).join(' | ')
async function raids () {
  return [...(await rcon('cv raids')).matchAll(/\b(R\d+)\b/g)].map(m => m[1])
}

async function arm (bot) {
  for (const slot of [0, 1]) await rcon(`item replace entity ${bot.username} hotbar.${slot} with minecraft:air`)
  await sleep(200)
  await rcon(`cv give ${bot.username} m4c`)
  await rcon(`cv give ${bot.username} ammo_556_m855 120`)
  await sleep(800)
  const slot = bot.inventory.slots.findIndex((s, i) => i >= 36 && i <= 44 && s && id(s) === 'm4c')
  if (slot >= 0) bot.setQuickBarSlot(slot - 36)
  return slot >= 0
}

/** Removes soldiers and drones around the proving ground's bays. */
async function clear (world) {
  for (const type of ['zombie', 'husk', 'drowned', 'bee']) {
    await rcon(`execute in minecraft:${world} run kill @e[type=minecraft:${type},x=60,y=65,z=50,distance=..200]`)
  }
}

/** A, B and C in one raid, A holding an M4C, all in their places; null when that failed. */
async function setUp () {
  round++
  const a = await make('A')
  const b = await make('B')
  const c = await make('C')
  await sleep(2500)
  for (const bot of [a, b, c]) await rcon(`op ${bot.username}`)
  b.chat(`/cv party invite ${c.username}`)
  await sleep(600)
  c.chat('/cv party accept')
  await sleep(600)
  const older = await raids()
  a.chat('/cv queue proving NORMAL SOLO')
  await sleep(300)
  b.chat('/cv queue proving NORMAL TRIO')
  const landed = await waitFor(() => [a, b, c].every(inRaid), 120000, 500)
  const world = a.worldName
  ours.push(...(await raids()).filter(id => !older.includes(id)))
  check('all three land in one raid', landed && b.worldName === world && c.worldName === world,
    [a, b, c].map(x => `${x.username}:${x.worldName}/${x.game.gameMode}`).join(' '))
  if (!landed) { await done([a, b, c]); return null }
  await sleep(3500) // spawn protection
  await clear(world)
  check('A holds an M4C', await arm(a))
  for (const [tag, bot] of Object.entries({ A: a, B: b, C: c })) {
    const [x, z, yaw] = AT[tag]
    await rcon(`execute as ${bot.username} at @s run tp @s ${x} 65 ${z} ${yaw} 0`)
  }
  return { a, b, c, world }
}

/** A fires at B (low once B crawls) until B is dead; the time B's replay began, or null. */
async function finish (a, b) {
  const dead = () => b.deadAt !== null
  for (let i = 0; i < 60 && !dead(); i++) {
    const target = a.players[b.username] && a.players[b.username].entity
    if (target) await a.lookAt(target.position.offset(0, target.metadata[PLAYER_POSE] === CRAWLING ? 0.3 : 1.1, 0), true)
    a.swingArm()
    await sleep(150)
    // Q reloads halfway in case the magazine runs dry.
    if (i === 30) { a._client.write('block_dig', { status: 4, location: { x: 0, y: 0, z: 0 }, face: 0, sequence: 0 }); await sleep(3000) }
  }
  await waitFor(() => titleAt(b, '击杀回放') !== null, 6000, 100)
  return titleAt(b, '击杀回放')
}

/**
 * The stand-ins B was sent for its replay (spawned from `since` on), each under the tag of the bot
 * whose name it wears (a stand-in's custom name is its player's, hidden), with the poses it was sent
 * (repeats folded, ms into the replay) and when it was sent its death.
 */
function standIns (b, since, bots) {
  const out = {}
  for (const [entityId, spawn] of b.mannequins) {
    if (spawn.at < since - 500) continue // the body, spawned at the death
    const name = b.names.get(entityId) || ''
    const best = Object.keys(bots).find(tag => name.includes(bots[tag].username)) || `?${entityId}`
    const poses = []
    for (const p of b.poses.filter(p => p.entityId === entityId)) {
      if (poses.length === 0 || poses[poses.length - 1].pose !== p.pose) poses.push({ pose: p.pose, at: p.at - since })
    }
    const death = b.deaths.find(d => d.entityId === entityId)
    out[best] = { entityId, poses, died: death ? death.at - since : null }
  }
  return out
}

const named = poses => poses.map(p => `${NAMES[p.pose] || p.pose}@${p.at}`).join(' ')
/** The poses in order, starting standing (the default, which a spawn does not send). */
const sequence = poses => {
  const list = poses.map(p => p.pose)
  if (list[0] !== STANDING) list.unshift(STANDING)
  return list.filter((p, i) => i === 0 || p !== list[i - 1])
}
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b)

/** Plays out the replay B is shown, then reads what it was sent; null when it was not sent all three. */
async function watch (bots, titled) {
  const b = bots.B
  await sleep(12000) // six seconds, the last at half speed, the fall, and some slack
  const cast = standIns(b, titled, bots)
  log('stand-ins as B was sent them', Object.fromEntries(Object.entries(cast).map(([k, v]) => [k, { ...v, poses: named(v.poses) }])))
  check('B was sent stand-ins of A, B and C', cast.A && cast.B && cast.C, Object.keys(cast))
  return cast.A && cast.B && cast.C ? cast : null
}

/** B's body, spawned for B at its death, is taken out of B's view for the replay and comes back after it. */
function bodyHidden (b, titled) {
  const bodies = [...b.mannequins].filter(([, s]) => s.at >= b.deadAt - 500 && s.at < titled - 500)
  check('B\'s body is spawned for B at its death', bodies.length === 1, `${bodies.length} bodies`)
  if (bodies.length !== 1) return
  const body = bodies[0][0]
  const gone = b.removals.find(r => r.entityId === body && r.at >= titled - 500)
  const back = gone && b.spawns.find(s => s.entityId === body && s.at > gone.at)
  check('B\'s body is out of B\'s view for the replay', gone && gone.at - titled < 1000, gone ? `removed ${gone.at - titled} ms into the replay` : 'never removed')
  check('B\'s body is back in B\'s view after the replay', back && back.at - titled > CLIP, back ? `back ${back.at - titled} ms into the replay` : 'never back')
}

async function down () {
  const set = await setUp()
  if (!set) return
  const { a, b, c } = set
  // Stand still for longer than the replay's six seconds, so they start with everyone in place.
  await sleep(7000)
  const downAt = Date.now()
  await rcon(`kill ${b.username}`)
  check('B is knocked down', await waitFor(() => titleAt(b, '倒地', downAt) !== null, 3000, 100), lastTitles(b))
  // Crawl a little, away from C (the bot moves at its walking speed: about a block), then A
  // finishes B.
  b.setControlState('forward', true)
  await sleep(250)
  b.setControlState('forward', false)
  const titled = await finish(a, b)
  check('B is finished off by A and gets the kill replay', titled !== null, lastTitles(b))
  if (titled === null) return done([a, b, c])
  const cast = await watch({ A: a, B: b, C: c }, titled)
  if (!cast) return done([a, b, c])
  check('B\'s stand-in stands, then crawls', same(sequence(cast.B.poses), [STANDING, CRAWLING]), named(cast.B.poses))
  // The replay plays the clip in real time up to its last second; B may have been down for all of it.
  const crawl = cast.B.poses.find(p => p.pose === CRAWLING)
  const wentDown = Math.max(0, CLIP - (b.deadAt - downAt))
  check('B\'s stand-in starts crawling about when B went down in the clip', crawl && Math.abs(crawl.at - wentDown) < 600,
    `crawl ${crawl && crawl.at} ms into the replay, B went down ${wentDown} ms into the clip`)
  // The last second plays at half speed, so the end of the clip comes 7 s into the replay.
  check('B\'s stand-in falls dead at the end of the clip', cast.B.died !== null && cast.B.died > CLIP + 500 && cast.B.died < CLIP + 1800,
    `died ${cast.B.died} ms into the replay`)
  for (const tag of ['A', 'C']) {
    check(`${tag}'s stand-in only stands`, cast[tag].poses.every(p => p.pose === STANDING), named(cast[tag].poses))
    check(`${tag}'s stand-in never dies`, cast[tag].died === null, `died ${cast[tag].died}`)
  }
  bodyHidden(b, titled)
  await done([a, b, c])
}

async function revive () {
  const set = await setUp()
  if (!set) return
  const { a, b, c } = set
  await sleep(1000)
  const downAt = Date.now()
  await rcon(`kill ${b.username}`)
  check('B is knocked down', await waitFor(() => titleAt(b, '倒地', downAt) !== null, 3000, 100), lastTitles(b))
  // C holds right click on B until B is up (five seconds), the way a held button repeats.
  const target = () => c.players[b.username] && c.players[b.username].entity
  await c.lookAt(target().position.offset(0, 0.3, 0), true)
  const up = await waitFor(async () => {
    const t = target()
    if (t) c._client.write('use_entity', { target: t.id, mouse: 0, hand: 0, sneaking: false })
    return titleAt(b, '已被救起', downAt) !== null
  }, 9000, 150)
  check('C revives B', up, lastTitles(b))
  if (!up) return done([a, b, c])
  // Up (after kneeling for 0.6 s), and then shot down again (C is still up, so a second knock-down)
  // and finished. C's last click must be older than the hold window by then, or it counts as
  // reviving B again and crouches over it.
  await sleep(1500)
  const titled = await finish(a, b)
  check('B is shot down again and finished by A, and gets the kill replay', titled !== null, lastTitles(b))
  if (titled === null) return done([a, b, c])
  log('B was up', b.deadAt - titleAt(b, '已被救起', downAt), 'ms before it died')
  const cast = await watch({ A: a, B: b, C: c }, titled)
  if (!cast) return done([a, b, c])
  // The clip may begin while B is still down: from there B kneels, stands and goes down again.
  const bSeq = sequence(cast.B.poses)
  check('B\'s stand-in crawls, kneels as it gets up, stands and crawls again', same(bSeq.slice(bSeq.indexOf(CROUCHING) - 1), [CRAWLING, CROUCHING, STANDING, CRAWLING]),
    named(cast.B.poses))
  const kneel = cast.B.poses.find(p => p.pose === CROUCHING)
  const stood = kneel && cast.B.poses.find(p => p.pose === STANDING && p.at > kneel.at)
  check('B\'s stand-in kneels for about 0.6 s (downed.get-up-ticks)', stood && stood.at - kneel.at >= 300 && stood.at - kneel.at <= 1000,
    stood ? `${stood.at - kneel.at} ms` : named(cast.B.poses))
  check('B\'s stand-in falls dead at the end of the clip', cast.B.died !== null && cast.B.died > CLIP + 500 && cast.B.died < CLIP + 1800,
    `died ${cast.B.died} ms into the replay`)
  const cSeq = sequence(cast.C.poses)
  check('C\'s stand-in crouches over B for the revive and stands up after it', same(cSeq, [STANDING, CROUCHING, STANDING]), named(cast.C.poses))
  const rose = cast.C.poses.find(p => p.pose === STANDING && p.at > 0)
  check('C\'s stand-in stands up as B kneels', rose && kneel && Math.abs(rose.at - kneel.at) < 400, `C up ${rose && rose.at}, B kneels ${kneel && kneel.at}`)
  check('C\'s stand-in never dies', cast.C.died === null, `died ${cast.C.died}`)
  check('A\'s stand-in only stands', cast.A.poses.every(p => p.pose === STANDING), named(cast.A.poses))
  check('A\'s stand-in never dies', cast.A.died === null, `died ${cast.A.died}`)
  await done([a, b, c])
}

async function done (bots) {
  for (const id of ours.splice(0)) { try { await rcon(`cv end ${id}`) } catch (e) {} }
  for (const bot of bots) bot.quit()
  await sleep(1500)
}

(async () => {
  const scenarios = { down, revive }
  const wanted = process.argv.slice(2).length ? process.argv.slice(2) : Object.keys(scenarios)
  for (const name of wanted) {
    log(`--- ${name}`)
    await scenarios[name]()
  }
})().catch(e => { log('ERROR', e.stack || e.message); failures.push('exception') }).finally(() => {
  log(failures.length ? `FAILED: ${failures.join('; ')}` : 'ALL PASSED')
  process.exit(failures.length)
})
