// How hard the soldiers are (issue #219), measured on the proving ground with one headless bot and
// soldiers posted by /cv ai spawn: how soon they spot a player, how soon they shoot, how often
// their rounds hit near and far, how long their bursts are and how far they follow. It prints the
// numbers, to set the config's before against its after, and fails only where they leave the
// limits below (which the defaults of #219 meet with room to spare).
//
//   node aitune.js                 every scenario
//   node aitune.js spot fire       only these (spot fire chase)
//
//   spot   On a stone field high above the map in daylight, a fresh patrol each time with A kept
//          straight in front of it as it turns: crouched still at 20 blocks, standing still at 30,
//          38 and 44 blocks. The seconds until it fights A (- for not within 15 s). Limits: seen
//          crouched at 20 within 12 s; never seen standing at 44 (past ai.awareness.sight 40).
//   fire   A guard on the field (slowed so it stays put), A standing in front of it (resistance
//          and healing, so it lives)
//          12 blocks away for 20 s, then a fresh guard and A 28 blocks away, each with an automatic
//          rifle (K47, M4C, SCR or KL7: in range at both). The seconds from
//          being spotted to the first round A hears, rounds per burst and the pause between bursts
//          (from the reports A hears), and the share of rounds that hit A (the server's debug
//          lines, which carry how far each shot went). Limits: the first round no sooner than 1.5 s
//          after the spot; bursts of at most 3 rounds.
//   chase  A patrol sees A 12 blocks in front of it, then A drops out of sight under the field,
//          40 blocks past the patrol's post. How far from its post the patrol gets and when it got
//          there. Limits: no further than ai.chase-leash x 6 blocks (+3), and there within 8 s.
//
// Needs a local test server (tools/shots/shots.py setup --port N) with RCON on and test mode on (the
// bot queues for the proving ground, a test map); it sets debug true and ai.operator-chance
// [0, 0, 0] and events.per-raid 0 in the server's config.yml while it runs (config.js) and puts the
// file back afterwards. Ports and folders come from env.js: PORT, RCON_PORT, RCON_PASSWORD,
// SERVER_DIR (the log is read from its logs/latest.log, or SERVER_LOG).
//
// Exit code: number of scenarios out of their limits.
const fs = require('fs')
const mineflayer = require('mineflayer')
const rconRaw = require('./rcon')
const env = require('./env')
const config = require('./config')

const PORT = env.PORT
const RCON = env.RCON
const MAP = 'proving'
const FIELD = { x1: 20, x2: 100, z1: 16, z2: 88, y: 120 }
const RIFLES = ['k47', 'm4c', 'scr', 'kl7']

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
const strip = s => s.replace(/§x(§[0-9a-f]){6}/gi, '').replace(/§./g, '')
const rcon = cmd => rconRaw(cmd, RCON).then(strip)
const run = Math.random().toString(36).slice(2, 5)
let serial = 0
const live = []
let raidWorld = ''

function make () {
  const name = `at${run}${(serial++).toString().padStart(2, '0')}`
  const bot = mineflayer.createBot({ host: '127.0.0.1', port: PORT, username: name, version: '1.21.11', auth: 'offline' })
  bot.worldName = ''
  const track = p => { if (p.worldState && p.worldState.name) bot.worldName = p.worldState.name.replace(/^minecraft:/, '') }
  bot._client.on('login', track)
  bot._client.on('respawn', track)
  bot._client.on('add_resource_pack', p => { for (const r of [3, 4, 0]) bot._client.write('resource_pack_receive', { uuid: p.uuid, result: r }) })
  bot.on('kicked', r => console.log(name, 'KICKED', JSON.stringify(r)))
  bot.on('error', e => console.log(name, 'ERROR', e.message))
  // Soldier reports as A hears them; one shot can come as two sounds in the same tick (two
  // distance bands crossfading), which count once.
  bot.reports = []
  let last = 0
  bot.on('soundEffectHeard', sound => {
    if (!/craftov:gun\.[a-z0-9_]+\.(near|mid|far|muff)$/.test(String(sound))) return
    const now = Date.now()
    if (now - last > 30) bot.reports.push(now)
    last = now
  })
  live.push(bot)
  return new Promise(resolve => bot.once('spawn', () => resolve(bot)))
}

async function quitAll () {
  for (const bot of live.splice(0)) { try { bot.quit('disconnect.quitting') } catch (e) {} }
  await sleep(500)
}

async function waitFor (pred, ms, step = 100) {
  const end = Date.now() + ms
  while (Date.now() < end) { if (await pred()) return true; await sleep(step) }
  return false
}

const landed = bot => bot.worldName.startsWith('craftov_raid_') && bot.game.gameMode === 'adventure'

async function land () {
  const bot = await make()
  await sleep(2500)
  bot.chat(`/cv queue ${MAP} NORMAL SOLO`)
  if (!await waitFor(() => landed(bot), 40000)) throw new Error(`not landed: ${bot.worldName} ${bot.game.gameMode}`)
  raidWorld = bot.worldName
  await sleep(3500)
  // A shot ends the soldiers' insertion grace at once.
  bot.setQuickBarSlot(1)
  await sleep(300)
  bot.swingArm()
  await sleep(500)
  await rcon(`effect give ${bot.username} resistance 600 4 true`)
  return bot
}

const inWorld = (bot, cmd) => rcon(`execute in minecraft:${bot.worldName} run ${cmd}`)

async function clearSoldiers (bot) {
  for (const type of ['zombie', 'husk', 'drowned']) await inWorld(bot, `kill @e[type=minecraft:${type}]`)
  await sleep(300)
}

async function soldiers () {
  const out = await rcon(`cv ai ${raidWorld}`)
  const list = []
  for (const line of out.split('\n')) {
    const m = line.match(/^(.+?) (\w+) (-?[\d.]+) (-?[\d.]+) (-?[\d.]+) 朝向 (-?[\d.]+) (\S+)(.*) ([0-9a-f-]{36})\s*$/)
    if (!m) continue
    const target = (m[8].match(/目标 (\S+)/) || [])[1] || null
    list.push({ kind: m[2], x: +m[3], y: +m[4], z: +m[5], yaw: +m[6], state: m[7], target, uuid: m[9] })
  }
  return list
}

async function post (bot, kind, x, y, z) {
  const before = new Set((await soldiers()).map(s => s.uuid))
  const reply = await rcon(`cv ai spawn ${kind} ${x} ${y} ${z} ${raidWorld}`)
  let fresh = null
  await waitFor(async () => { fresh = (await soldiers()).find(s => !before.has(s.uuid)); return !!fresh }, 2000, 200)
  if (!fresh) throw new Error(`no soldier posted: ${reply}`)
  return fresh
}

const soldier = async uuid => (await soldiers()).find(s => s.uuid === uuid) || null

function ahead (s, dist) {
  const r = s.yaw * Math.PI / 180
  return { x: s.x - Math.sin(r) * dist, z: s.z + Math.cos(r) * dist }
}

async function field (bot) {
  await inWorld(bot, `fill ${FIELD.x1} ${FIELD.y} ${FIELD.z1} ${FIELD.x2} ${FIELD.y} ${FIELD.z2} minecraft:smooth_stone`)
}

/** Keeps A still {@code dist} blocks in front of the soldier as it turns; seconds until it fights A, or null. */
async function hold (bot, uuid, dist, ms, crouch) {
  bot.setControlState('sneak', crouch)
  const start = Date.now()
  let spotted = null
  while (Date.now() - start < ms) {
    const s = await soldier(uuid)
    if (!s) break
    if (s.state === '交战' && s.target === bot.username) { spotted = (Date.now() - start) / 1000; break }
    const p = ahead(s, dist)
    const face = Math.atan2(-(s.x - p.x), s.z - p.z) * 180 / Math.PI
    await inWorld(bot, `tp ${bot.username} ${p.x.toFixed(2)} ${FIELD.y + 1} ${p.z.toFixed(2)} ${face.toFixed(1)} 0`)
    await sleep(250)
  }
  bot.setControlState('sneak', false)
  return spotted
}

function logSize () {
  try { return fs.statSync(env.LOG).size } catch (e) { return 0 }
}

function logSince (from) {
  try {
    const buf = fs.readFileSync(env.LOG)
    return buf.subarray(Math.min(from, buf.length)).toString('utf8').split('\n')
  } catch (e) { return [] }
}

const fmt = (v, d = 1) => v === null || v === undefined || Number.isNaN(v) ? '-' : v.toFixed(d)
const mean = a => a.length ? a.reduce((x, y) => x + y, 0) / a.length : NaN

const scenarios = {
  async spot () {
    const A = await land()
    await field(A)
    const cases = [['crouched', 20, true], ['standing', 30, false], ['standing', 38, false], ['standing', 44, false]]
    const out = {}
    for (const [how, dist, crouch] of cases) {
      await clearSoldiers(A)
      await inWorld(A, `tp ${A.username} 30.5 ${FIELD.y + 1} 20.5`)
      await sleep(1200)
      const patrol = await post(A, 'patrol', 60.5, FIELD.y + 1, 52.5)
      out[`${how} ${dist}`] = await hold(A, patrol.uuid, dist, 15000, crouch)
    }
    const problems = []
    if (out['crouched 20'] === null || out['crouched 20'] > 12) problems.push('crouched at 20 blocks: not seen within 12 s')
    if (out['standing 44'] !== null) problems.push(`standing at 44 blocks: seen after ${fmt(out['standing 44'])} s`)
    return [problems.length ? 'FAIL' : 'PASS', `${problems.join('; ') || 'within limits'} | seconds to be spotted: ${Object.entries(out).map(([k, v]) => `${k} ${fmt(v)}`).join(', ')}`]
  },

  async fire () {
    const A = await land()
    await field(A)
    const heal = setInterval(() => rcon(`effect give ${A.username} instant_health 1 3 true`).catch(() => {}), 1500)
    const rows = []
    try {
      for (const dist of [12, 28]) {
        await clearSoldiers(A)
        await inWorld(A, `tp ${A.username} 60.5 ${FIELD.y + 1} ${(40.5 + dist).toFixed(1)} 180 0`)
        await sleep(1200)
        // A guard with an automatic rifle in range at both distances (K47, M4C, SCR or KL7), so
        // every run compares the same kind of fire: soldiers draw their guns at random.
        let guard = null
        let gun = null
        for (let i = 0; i < 15 && !guard; i++) {
          const g = await post(A, 'guard', 60.5, FIELD.y + 1, 40.5)
          gun = ((await rcon(`data get entity ${g.uuid} equipment.mainhand.components."minecraft:custom_data".PublicBukkitValues."craftov:id"`)).match(/"([a-z0-9_]+)"/) || [])[1] || null
          if (RIFLES.includes(gun)) guard = g
          else await rcon(`execute in minecraft:${A.worldName} run kill ${g.uuid}`)
        }
        if (!guard) throw new Error('no guard with an automatic rifle in 15 tries')
        // Held where it stands (it would walk in to its gun's range), so the distance is the one set.
        await rcon(`effect give ${guard.uuid} slowness infinite 255 true`)
        await rcon(`execute in minecraft:${A.worldName} as ${guard.uuid} at @s run tp @s ~ ~ ~ facing entity ${A.username}`)
        const logFrom = logSize()
        const r0 = A.reports.length
        let spottedAt = null
        await waitFor(async () => {
          const s = await soldier(guard.uuid)
          if (s && s.state === '交战') { spottedAt = Date.now(); return true }
          return false
        }, 15000, 100)
        if (spottedAt === null) { rows.push({ dist, spotted: false }); continue }
        await sleep(20000)
        const reports = A.reports.slice(r0).filter(t => t >= spottedAt - 200)
        const bursts = []
        const pauses = []
        let size = 0
        for (let i = 0; i < reports.length; i++) {
          size++
          const gap = i + 1 < reports.length ? reports[i + 1] - reports[i] : Infinity
          if (gap > 450) {
            bursts.push(size)
            size = 0
            if (gap !== Infinity) pauses.push(gap / 1000)
          }
        }
        let shots = 0
        let hits = 0
        const dists = []
        for (const line of logSince(logFrom)) {
          const m = line.match(new RegExp(`\\[debug\\] ai \\S+ shot ${A.username} dist=([0-9.]+) .* hits=(\\d+)`))
          if (!m) continue
          shots++
          hits += Number(m[2]) > 0 ? 1 : 0
          dists.push(Number(m[1]))
        }
        rows.push({
          dist,
          gun,
          spotted: true,
          first: reports.length ? (reports[0] - spottedAt) / 1000 : null,
          rounds: reports.length,
          burst: mean(bursts),
          burstMax: bursts.length ? Math.max(...bursts) : null,
          pause: mean(pauses),
          shots,
          hits,
          shotDist: mean(dists)
        })
      }
    } finally {
      clearInterval(heal)
    }
    const problems = []
    for (const r of rows) {
      if (!r.spotted) { problems.push(`${r.dist} blocks: never spotted`); continue }
      if (r.first !== null && r.first < 1.5) problems.push(`${r.dist} blocks: first round ${fmt(r.first)} s after the spot`)
      if (r.burstMax !== null && r.burstMax > 3) problems.push(`${r.dist} blocks: a burst of ${r.burstMax}`)
    }
    const text = rows.map(r => !r.spotted ? `${r.dist} m: not spotted`
      : `${r.dist} m (${r.gun}): first round ${fmt(r.first)} s, ${r.rounds} rounds in 20 s, bursts ${fmt(r.burst)} (max ${r.burstMax}), pauses ${fmt(r.pause)} s, hit ${r.hits}/${r.shots} = ${r.shots ? (100 * r.hits / r.shots).toFixed(0) : '-'}% at ${fmt(r.shotDist)} m`).join('; ')
    return [problems.length ? 'FAIL' : 'PASS', `${problems.join('; ') || 'within limits'} | ${text}`]
  },

  async chase () {
    const A = await land()
    await field(A)
    await clearSoldiers(A)
    const home = { x: 60.5, z: 40.5 }
    await inWorld(A, `tp ${A.username} ${home.x} ${FIELD.y + 1} ${home.z + 12} 180 0`)
    await sleep(800)
    const patrol = await post(A, 'patrol', home.x, FIELD.y + 1, home.z)
    await rcon(`execute in minecraft:${A.worldName} as ${patrol.uuid} at @s run tp @s ~ ~ ~ facing entity ${A.username}`)
    const seen = await waitFor(async () => { const s = await soldier(patrol.uuid); return s && s.state === '交战' }, 15000, 150)
    if (!seen) return ['FAIL', 'the patrol never spotted A']
    // Out of sight under the field, 40 blocks past the post: where it saw A go.
    await inWorld(A, `fill ${home.x - 2} ${FIELD.y - 4} ${home.z + 38} ${home.x + 2} ${FIELD.y - 4} ${home.z + 42} minecraft:stone`)
    await inWorld(A, `tp ${A.username} ${home.x} ${FIELD.y - 3} ${home.z + 40}`)
    const t0 = Date.now()
    let far = 0
    let farAt = 0
    while (Date.now() - t0 < 15000) {
      const s = await soldier(patrol.uuid)
      if (!s) break
      const d = Math.hypot(s.x - home.x, s.z - home.z)
      // Pursuit is over once it gets no further: the furthest point and when it got there (a
      // patrol back on its rounds afterwards wanders within its leash, nearer than that).
      if (d > far + 0.3) { far = d; farAt = (Date.now() - t0) / 1000 }
      await sleep(250)
    }
    const leash = Number(config.get(fs.readFileSync(config.FILE, 'utf8'), 'ai.chase-leash') || 3)
    const problems = []
    if (far > leash * 6 + 3) problems.push(`went ${fmt(far)} blocks from its post (leash ${leash} x 6)`)
    if (farAt > 8) problems.push(`still pushing out ${fmt(farAt)} s after losing A`)
    return [problems.length ? 'FAIL' : 'PASS', `${problems.join('; ') || 'within limits'} | furthest from its post ${fmt(far)} blocks, ${fmt(farAt)} s after A dropped out of sight`]
  }
}

;(async () => {
  const wanted = process.argv.slice(2)
  const names = wanted.length ? wanted : Object.keys(scenarios)
  const restore = await config.pin({ debug: true, 'ai.operator-chance': [0, 0, 0], 'events.per-raid': 0 }, { rcon, log: () => {} })
  let failures = 0
  try {
    for (const name of names) {
      let result
      try {
        result = await scenarios[name]()
      } catch (e) {
        result = ['FAIL', e.stack]
      }
      await quitAll()
      await sleep(2000)
      if (result[0] !== 'PASS') failures++
      console.log(`${result[0]} ${name}: ${result[1]}`)
    }
  } finally {
    await restore()
  }
  process.exit(failures)
})()
