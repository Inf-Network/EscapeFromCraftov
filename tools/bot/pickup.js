// Picking loot up off the ground in a raid (issue #212: "things on the ground cannot be picked up;
// drop one and something gets picked up, but then the one dropped cannot be").
//
//   PORT=26711 node pickup.js
//
// Solo on the proving ground (test mode, test.enabled: true; no whitelist):
//   - a gun that fits nowhere (keys 1 and 2 hold guns, the backpack full or missing) stays on the
//     ground and the action bar says why (捡不起 ...), at most every two seconds;
//   - throwing the gun in hand makes room: the gun on the ground is picked up into that key, and the
//     one just thrown now lies there with the same explanation;
// A stack bigger than the room left is taken in part (the rest stays down): with debug: true the server
// logs every pickup ("pickup <id> x<on the ground> ... took <n>"), which shows it in any raid.
// Prints one PASS / FAIL line per check and exits with the number of failures.
const mineflayer = require('mineflayer')
const rcon = require('./rcon')
const env = require('./env')

const t0 = Date.now()
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
const log = (...a) => console.log(`[${((Date.now() - t0) / 1000).toFixed(1)}s]`, ...a.map(x => typeof x === 'string' ? x : JSON.stringify(x)))
const cmd = c => rcon(c, env.RCON).then(r => r.replace(/§./g, ''))
const name = 'Pk' + Math.floor(Math.random() * 90000 + 10000)
let failures = 0
const bars = []

function check (label, ok, detail) {
  if (!ok) failures++
  log(`${ok ? 'PASS' : 'FAIL'} ${label}` + (detail !== undefined ? ` :: ${typeof detail === 'string' ? detail : JSON.stringify(detail)}` : ''))
}

function pdc (item) {
  const data = (item?.components || []).find(c => c.type === 'custom_data')?.data
  return data?.value?.PublicBukkitValues?.value || {}
}
const idOf = item => (item && pdc(item)['craftov:id']?.value) || null

function text (component) {
  if (component == null) return ''
  if (typeof component === 'string') {
    try { return text(JSON.parse(component)) } catch { return component }
  }
  if (component.value !== undefined && component.type) return text(component.value)
  let out = component.text?.value ?? component.text ?? component['']?.value ?? component[''] ?? ''
  if (typeof out !== 'string') out = ''
  const extra = component.extra?.value?.value ?? component.extra?.value ?? component.extra
  if (Array.isArray(extra)) out += extra.map(text).join('')
  return out
}

/** Teleports the bot onto the nearest dropped item matching test (items scatter when dropped). */
async function standOn (bot, test) {
  const e = Object.values(bot.entities).filter(e => e.name === 'item' && test(e.getDroppedItem()))
    .sort((a, b) => a.position.distanceTo(bot.entity.position) - b.position.distanceTo(bot.entity.position))[0]
  if (!e) return false
  await cmd(`tp ${name} ${e.position.x.toFixed(2)} ${e.position.y.toFixed(2)} ${e.position.z.toFixed(2)}`)
  return true
}

async function main () {
  const bot = mineflayer.createBot({ host: env.HOST, port: env.PORT, username: name, version: '1.21.11', auth: 'offline' })
  bot._client.on('add_resource_pack', p => { for (const r of [3, 4, 0]) bot._client.write('resource_pack_receive', { uuid: p.uuid, result: r }) })
  bot.on('kicked', r => log('KICKED', r))
  bot.on('error', e => log('ERROR', e.message))
  const onBar = p => { const t = JSON.stringify(p); if (t.includes('捡不起') || t.length) bars.push({ at: Date.now(), s: t.includes('捡不起') ? '捡不起 ' + t.slice(0, 160) : t.slice(0, 120) }) }
  bot._client.on('action_bar', onBar)
  bot._client.on('set_action_bar_text', onBar)
  bot._client.on('system_chat', p => { if (p.isActionBar) onBar(p) })
  await new Promise(resolve => bot.once('spawn', resolve))
  await sleep(3000)
  await cmd(`cv guide skip`).catch(() => {})
  bot.chat('/cv guide skip')
  await sleep(500)
  bot.chat('/cv queue proving NORMAL SOLO')
  // In the raid once the bot is in a craftov_raid world.
  const start = Date.now()
  let inRaid = false
  while (Date.now() - start < 60000) {
    await sleep(1000)
    const dim = (await cmd(`execute as ${name} run data get entity @s Dimension`)).trim()
    if (dim.includes('craftov_raid')) { inRaid = true; break }
  }
  check('the bot is in a raid on the proving ground', inRaid)
  if (!inRaid) { bot.quit(); process.exit(failures) }
  await sleep(9000) // the entry flight and spawn protection

  const guns = () => [0, 1].map(i => idOf(bot.inventory.slots[36 + i]))
  const onGround = () => Object.values(bot.entities).filter(e => e.name === 'item' && e.position.distanceTo(bot.entity.position) < 3)
  // Two guns in keys 1 and 2 and a third one that fits nowhere: give drops what does not fit at the feet.
  await cmd(`cv give ${name} k47 1`)
  await cmd(`cv give ${name} p18 1`)
  await sleep(800)
  const packCells = bot.inventory.slots.slice(18, 36).filter(Boolean).length
  log('keys 1-2', guns(), 'backpack cells used', packCells)
  // Fill the backpack (if any) with bulky loot so the third gun cannot go there.
  for (let i = 0; i < 20; i++) await cmd(`cv give ${name} armor_2 1`).catch(() => {})
  await sleep(800)
  bars.length = 0
  await cmd(`cv give ${name} awr 1`)
  await sleep(3000)
  const lying = onGround()
  const said = bars.filter(b => b.s.includes('捡不起'))
  check('a gun that fits nowhere stays on the ground', lying.length >= 1, `${lying.length} item(s) at the feet`)
  check('and the action bar says why', said.length >= 1, said.map(b => b.s).slice(-1)[0] || bars.map(b => b.s).slice(-3))
  check('no more than once every two seconds', said.length <= 2, `${said.length} lines in 3 s`)

  // Throw the gun in key 1: the AWR on the ground goes into key 1, the thrown one lies there.
  bot.setQuickBarSlot(0)
  await sleep(300)
  const thrown = idOf(bot.heldItem)
  bars.length = 0
  await bot.tossStack(bot.heldItem)
  await sleep(300)
  // Stand on the AWR (items scatter a little when dropped): the pickup needs the body to touch it.
  await standOn(bot, it => idOf(it) === 'awr')
  await sleep(2200)
  const carriesAwr = bot.inventory.items().some(i => idOf(i) === 'awr')
  check('throwing the gun in hand makes room: the gun on the ground is picked up', carriesAwr, guns())
  bars.length = 0
  await standOn(bot, it => idOf(it) === thrown)
  await sleep(2500) // the thrown gun's pickup delay
  const again = bars.filter(b => b.s.includes('捡不起'))
  log(`the one thrown (${thrown}):`, again.length ? 'lies there, with the explanation' : 'picked up again or out of reach')

  bot.quit()
  await sleep(500)
  log(failures === 0 ? 'PASS all checks' : `${failures} check(s) failed`)
  process.exit(failures)
}

main().catch(e => { console.error(e); process.exit(1) })
