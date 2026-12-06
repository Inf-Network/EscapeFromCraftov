// Stamina (issue #220), measured on the proving ground with one headless bot sprinting for real
// (mineflayer's own physics, forward and sprint held) round a wide circle on a stone field high
// above the map. Stamina is read from /cv slide <bot> every 250 ms.
//
//   sprint   From a full bar under the comfortable load: the seconds until A is out of breath
//            (stamina.sprint-drain), then, standing still, until it may sprint again (recover-at)
//            and until the bar is full (regen-delay-ticks and regen).
//   jump     From a full bar, standing: what one jump costs (stamina.jump-cost).
//   slide    From a full bar: what one slide costs (slide.stamina-multiplier x sprint-drain a tick).
//
// Each figure is checked against what the server's config.yml says it should be (within 15%),
// and printed, to set the old numbers against the new.
//
//   PORT=26611 node stamina.js [sprint jump slide]
//
// Needs a local test server (tools/shots/shots.py setup --port N) with RCON and test mode on (the
// bot queues for the proving ground, a test map). Ports and folders come from env.js.
// Exit code: number of failed checks.
const fs = require('fs')
const mineflayer = require('mineflayer')
const rconRaw = require('./rcon')
const env = require('./env')
const config = require('./config')

const PORT = env.PORT
const RCON = env.RCON
const FIELD = { x1: 20, x2: 100, z1: 16, z2: 88, y: 120 }
const CENTRE = { x: 60.5, z: 52.5 }

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
const strip = s => s.replace(/§x(§[0-9a-f]){6}/gi, '').replace(/§./g, '')
const rcon = cmd => rconRaw(cmd, RCON).then(strip)
const name = `st${Math.random().toString(36).slice(2, 7)}`
let failures = 0

function check (what, ok, detail) {
  if (!ok) failures++
  console.log(`${ok ? 'PASS' : 'FAIL'} ${what}${detail ? ' :: ' + detail : ''}`)
}

/** A number from the server's config.yml (its own value, or the jar default given here). */
function setting (key, fallback) {
  const raw = config.get(fs.readFileSync(config.FILE, 'utf8'), key)
  const value = raw === undefined ? NaN : Number(raw)
  return Number.isFinite(value) ? value : fallback
}

async function info () {
  const text = await rcon(`cv slide ${name}`)
  const num = re => { const m = text.match(re); return m ? Number(m[1]) : null }
  return { stamina: num(/stamina=(-?[\d.]+)/), exhausted: /exhausted=true/.test(text), weight: num(/weight=(-?[\d.]+)/), spent: num(/spent=(-?[\d.]+)/), ticks: num(/ticks=(\d+)/) }
}

async function waitFor (pred, ms, step = 100) {
  const end = Date.now() + ms
  while (Date.now() < end) { if (await pred()) return true; await sleep(step) }
  return false
}

/** The keys held, as one player_input packet (mineflayer's own sends shift alone). */
function keys (bot, k = {}) {
  bot._client.write('player_input', { inputs: { forward: !!k.forward, backward: false, left: false, right: false, jump: false, shift: !!k.shift, sprint: !!k.sprint } })
}

/** The sprint command (mineflayer's own sends an action id 1.21.11 reads as something else). */
function sprinting (bot, on) {
  bot._client.write('entity_action', { entityId: bot.entity.id, actionId: on ? 'start_sprinting' : 'stop_sprinting', jumpBoost: 0 })
}

/** mineflayer moves the bot at sprint pace; the server is told the keys and the sprint. */
function run (bot) {
  bot.setControlState('forward', true)
  bot.setControlState('sprint', true)
  keys(bot, { forward: true, sprint: true })
  sprinting(bot, true)
}

function halt (bot) {
  bot.clearControlStates()
  keys(bot, {})
  sprinting(bot, false)
}

const within = (got, want, share = 0.15) => got !== null && Math.abs(got - want) <= Math.max(0.3, want * share)

;(async () => {
  const bot = mineflayer.createBot({ host: '127.0.0.1', port: PORT, username: name, version: '1.21.11', auth: 'offline' })
  bot.worldName = ''
  const track = p => { if (p.worldState && p.worldState.name) bot.worldName = p.worldState.name.replace(/^minecraft:/, '') }
  bot._client.on('login', track)
  bot._client.on('respawn', track)
  bot._client.on('add_resource_pack', p => { for (const r of [3, 4, 0]) bot._client.write('resource_pack_receive', { uuid: p.uuid, result: r }) })
  bot.on('error', e => console.log('ERROR', e.message))
  await new Promise(resolve => bot.once('spawn', resolve))
  await sleep(2500)
  bot.chat('/cv queue proving NORMAL SOLO')
  if (!await waitFor(() => bot.worldName.startsWith('craftov_raid_') && bot.game.gameMode === 'adventure', 40000)) {
    console.log('FAIL not landed')
    process.exit(2)
  }
  await sleep(3500)
  const inWorld = cmd => rcon(`execute in minecraft:${bot.worldName} run ${cmd}`)
  await inWorld(`fill ${FIELD.x1} ${FIELD.y} ${FIELD.z1} ${FIELD.x2} ${FIELD.y} ${FIELD.z2} minecraft:smooth_stone`)
  for (const type of ['zombie', 'husk', 'drowned']) await inWorld(`kill @e[type=minecraft:${type}]`)
  await rcon(`effect give ${name} resistance 600 4 true`)
  const drain = setting('stamina.sprint-drain', 0.2)
  const regen = setting('stamina.regen', 0.6)
  const delay = setting('stamina.regen-delay-ticks', 10)
  const recoverAt = setting('stamina.recover-at', 25)
  const jumpCost = setting('stamina.jump-cost', 3.5)
  const slideMult = setting('slide.stamina-multiplier', 2.0)
  const comfort = setting('stamina.comfort-kg', 32)
  const wanted = process.argv.slice(2)
  const want = s => !wanted.length || wanted.includes(s)
  const start = await info()
  console.log(`config: sprint-drain ${drain}, regen ${regen}, regen-delay-ticks ${delay}, recover-at ${recoverAt}, jump-cost ${jumpCost}, slide x${slideMult}; carrying ${start.weight} kg (comfort ${comfort})`)
  const toCentre = async (yaw = 0) => { await inWorld(`tp ${name} ${CENTRE.x + 28} ${FIELD.y + 1} ${CENTRE.z} ${yaw} 0`); await sleep(800) }

  if (want('sprint')) {
    await toCentre()
    await rcon(`cv slide ${name} stamina 100`)
    // Round the circle: about 0.2 rad a second at a sprint's 5.6 blocks a second is a radius of 28.
    let yaw = 0
    await bot.look(yaw, 0, true)
    run(bot)
    const t0 = Date.now()
    let out = null
    const turn = setInterval(() => { yaw += 0.04; bot.look(yaw, 0, true).catch(() => {}) }, 200)
    while (Date.now() - t0 < 60000) {
      const s = await info()
      if (s.exhausted || s.stamina <= 0) { out = (Date.now() - t0) / 1000; break }
      await sleep(250)
    }
    clearInterval(turn)
    halt(bot)
    const stop = Date.now()
    let again = null
    let full = null
    while (Date.now() - stop < 40000 && full === null) {
      const s = await info()
      if (again === null && !s.exhausted) again = (Date.now() - stop) / 1000
      if (s.stamina >= 99.9) full = (Date.now() - stop) / 1000
      await sleep(250)
    }
    const sprintFor = 100 / drain / 20
    const back = delay / 20 + recoverAt / regen / 20
    const refill = delay / 20 + 100 / regen / 20
    console.log(`sprint: out of breath after ${out === null ? '-' : out.toFixed(1)} s (config ${sprintFor.toFixed(1)} s); may sprint again after ${again === null ? '-' : again.toFixed(1)} s (${back.toFixed(1)} s); full after ${full === null ? '-' : full.toFixed(1)} s (${refill.toFixed(1)} s)`)
    check('sprint: a full bar lasts as long as sprint-drain says', within(out, sprintFor), `${out} s`)
    check('sprint: sprinting again after recover-at', within(again, back, 0.25), `${again} s`)
    check('sprint: the bar refills as regen says', within(full, refill), `${full} s`)
  }

  if (want('jump')) {
    await toCentre()
    await rcon(`cv slide ${name} stamina 100`)
    await sleep(300)
    // Read before stamina.regen-delay-ticks (0.5 s) have passed, or it is coming back already.
    bot.setControlState('jump', true)
    await sleep(100)
    bot.setControlState('jump', false)
    await sleep(200)
    const s = await info()
    const cost = 100 - s.stamina
    console.log(`jump: one jump cost ${cost.toFixed(2)} (config ${jumpCost})`)
    check('jump: a jump costs jump-cost', within(cost, jumpCost, 0.1), `${cost}`)
  }

  if (want('slide')) {
    await toCentre(90)
    await sleep(2000)
    await rcon(`cv slide ${name} stamina 100`)
    // Sprint west along the field, then tap sneak twice (the vanilla client's player_input: forward,
    // sprint and shift together; mineflayer's own sneak would send shift alone).
    await bot.look(Math.PI / 2, 0, true)
    run(bot)
    await sleep(900)
    keys(bot, { forward: true, sprint: true, shift: true })
    await sleep(100)
    keys(bot, { forward: true, sprint: true })
    await sleep(100)
    keys(bot, { forward: true, sprint: true, shift: true })
    await sleep(1500)
    halt(bot)
    await sleep(300)
    const s = await info()
    const want = slideMult * drain
    console.log(`slide: ${s.spent === null ? 'no slide' : `${s.spent.toFixed(2)} over ${s.ticks} ticks = ${(s.spent / s.ticks).toFixed(3)} a tick`} (config ${want.toFixed(3)} a tick)`)
    check('slide: a slide costs stamina-multiplier x sprint-drain a tick', s.spent !== null && within(s.spent / s.ticks, want, 0.1), s.spent === null ? 'no slide' : `${s.spent} over ${s.ticks}`)
  }

  bot.quit()
  await sleep(500)
  process.exit(failures)
})()
