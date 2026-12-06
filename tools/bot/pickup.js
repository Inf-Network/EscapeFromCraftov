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
//   - a stack of ammo bigger than the room left in the pockets, rig and backpack is taken in part:
//     what fits goes on the player and the rest stays on the ground.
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
  await sleep(2500)
  const nowGuns = guns()
  check('throwing the gun in hand makes room: the gun on the ground is picked up', nowGuns.includes('awr'), nowGuns)
  await sleep(2500) // the thrown gun's pickup delay
  const again = bars.filter(b => b.s.includes('捡不起'))
  check(`and the one thrown (${thrown}) now lies there with the same explanation`, again.length >= 1 && onGround().length >= 1,
    again.map(b => b.s).slice(-1)[0] || 'no line')

  // Ammo: with nothing but pockets (clear takes the rig and backpack), one pocket holds 40 rounds and
  // the other four hold meds, so 20 more rounds fit. 60 more: give puts 20 on and drops 40 at the feet.
  // Throwing 30 rounds away (out of reach) leaves room for 30: the 40 at the feet are taken in part.
  await cmd(`clear ${name}`)
  await sleep(500)
  const ammo = () => bot.inventory.items().filter(i => idOf(i) === 'ammo_556_m855').reduce((n, i) => n + i.count, 0)
  await cmd(`cv give ${name} ammo_556_m855 40`)
  for (const med of ['bandage', 'hemostat', 'splint', 'painkiller']) await cmd(`cv give ${name} ${med} 1`)
  await sleep(800)
  await cmd(`cv give ${name} ammo_556_m855 60`)
  await sleep(1500)
  const full = ammo()
  log('ammo carried with every pocket taken', full)
  // Q over the slot in the inventory (window click, drop key): Q in hand is the reload key.
  const stack = bot.inventory.items().find(i => idOf(i) === 'ammo_556_m855')
  bot.look(bot.entity.yaw, -0.2, true)
  for (let i = 0; i < 30; i++) { await bot.clickWindow(stack.slot, 0, 4).catch(() => {}); await sleep(40) }
  await sleep(300)
  log('ammo right after throwing 30', ammo())
  await sleep(4000)
  const after = ammo()
  const left = onGround().map(e => e.getDroppedItem()).filter(i => idOf(i) === 'ammo_556_m855').map(i => i.count)
  log('after throwing 30 rounds away', after, 'ammo stacks at the feet', left)
  check('a stack bigger than the room left is taken in part: the pocket is full again', after === full, `${after} of ${full}`)
  check('and the rest stays on the ground', left.includes(10), left)

  bot.quit()
  await sleep(500)
  log(failures === 0 ? 'PASS all checks' : `${failures} check(s) failed`)
  process.exit(failures)
}

main().catch(e => { console.error(e); process.exit(1) })
