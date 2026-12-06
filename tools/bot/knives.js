// Knives are the profile's, never items (issue #214): key 3 always holds the knife in use, built
// from the profile; knives are unlocked at the trader (or in 外观) and changed in 外观.
//
//   slot      a fresh player's key 3 holds the starter knife, marked as the profile's; the saved
//             loadout has no knife in it; Q on it drops nothing
//   click     a click on key 3 in the inventory opens 外观 instead of picking the knife up
//   unlock    the trader's weapon page: a first click on the tactical knife only asks to confirm,
//             a second unlocks it for its price, a third takes nothing more; the profile lists it
//   use       外观: the tactical knife's tab, then its button at the top right puts it on key 3
//   stash     the stash panel's key 3 opens 外观 instead of storing it, and a click on key 3 in the
//             bottom inventory of the stash and of the secure container stores nothing
//   give      /cv give of a machete unlocks it and puts it on key 3; no machete item is left anywhere
//   raid      in a raid key 3 still holds the machete; a click on it there says knives are changed in
//             the lobby; after dying the machete is back on key 3 and the loadout still holds no knife
//   migrate   B's save edited the old way (a karambit on key 3 of the loadout, a machete in the stash,
//             a tactical knife in the mailbox and in a letter, a preset with a karambit on key 3):
//             on login all three are unlocked, the karambit is in use and on key 3, the stash,
//             mailbox, letter and preset hold no knife, and B is told
//
//   PORT=26611 node knives.js      env: PORT, RCON_PORT, RCON_PASSWORD, SERVER_DIR (env.js)
//
// Server config: test.enabled true (the bot queues for the proving ground), a short
// match.wait-seconds. Exit code: the number of failed checks (2+ when it broke).
const fs = require('fs')
const path = require('path')
const c = require('./common')

const PLAYER_KEY3 = 38 // key 3 in the player's own inventory window
const CHEST_KEY3 = 81 + 2 // key 3 under a six-row menu
const owned = item => JSON.stringify(item && item.components || '').includes('owned_knife')
const key3 = bot => bot.inventory.slots[PLAYER_KEY3]
const profileFile = name => path.join(c.env.DATA, 'data', 'players', c.offlineUuid(name) + '.json')
const knifeIds = ['knife_starter', 'knife_tactical', 'knife_machete', 'knife_karambit']
const hasKnife = records => (records || []).some(r => r && (knifeIds.includes(r.id) || hasKnife(r.contents)))
const title = win => JSON.stringify(win && win.title || '')

/** The saved profile once `pred` holds for it (saves are queued), or the last one read. */
async function saved (name, pred, ms = 8000) {
  let p = c.profile(name)
  await c.waitFor(() => pred(p = c.profile(name)), ms, 300)
  return p
}

async function closeWindow (bot) {
  if (bot.currentWindow) bot.closeWindow(bot.currentWindow)
  await c.sleep(400)
}

async function main () {
  const a = await c.make('Kna' + c.tag, { quiet: true })
  const A = a.username
  await c.sleep(1500)

  // slot
  c.check('slot: key 3 holds the starter knife, the profile\'s', c.itemId(key3(a)) === 'knife_starter' && owned(key3(a)), c.itemId(key3(a)))
  const p0 = await saved(A, p => p.loadout)
  c.check('slot: the saved loadout holds no knife', p0.loadout && !hasKnife(Object.values(p0.loadout)), JSON.stringify(p0.loadout && p0.loadout['2']))
  a.setQuickBarSlot(2)
  await c.sleep(300)
  c.dropKey(a)
  await c.sleep(800)
  c.check('slot: Q drops nothing, the knife stays on key 3', c.itemId(key3(a)) === 'knife_starter')

  // click
  const skins = await c.openWith(a, () => a.clickWindow(PLAYER_KEY3, 0, 0))
  c.check('click: a click on key 3 opens 外观', !!skins && title(skins).includes('外观'), title(skins).slice(0, 80))
  c.check('click: the knife is still on key 3, nothing on the cursor', c.itemId(key3(a)) === 'knife_starter' && !a.inventory.cursor)
  await closeWindow(a)

  // unlock
  await c.rcon(`cv money ${A} 200000`)
  const before = await c.money(A)
  const trader = await c.openWith(a, () => a.chat('/cv trader'))
  const tactical = trader ? trader.slots.findIndex((s, i) => i < 45 && c.itemId(s) === 'knife_tactical') : -1
  c.check('unlock: the trader\'s weapon page lists the tactical knife', tactical >= 0)
  if (tactical >= 0) {
    a.clickWindow(tactical, 0, 0)
    await c.sleep(800)
    c.check('unlock: the first click only asks to confirm', before - await c.money(A) === 0, before - await c.money(A))
    a.clickWindow(tactical, 0, 0)
    await c.sleep(800)
    const paid = before - await c.money(A)
    c.check('unlock: the second click unlocks the tactical knife for ◈20,700', paid === 20700, paid)
    a.clickWindow(tactical, 0, 0)
    await c.sleep(800)
    c.check('unlock: a second click takes nothing more', before - await c.money(A) === paid, before - await c.money(A))
  }
  await closeWindow(a)
  const p1 = await saved(A, p => (p.knives || []).includes('knife_tactical'))
  c.check('unlock: the profile lists the tactical knife', (p1.knives || []).includes('knife_tactical'), p1.knives)
  c.check('unlock: still the starter knife on key 3', c.itemId(key3(a)) === 'knife_starter')

  // use
  const menu = await c.openWith(a, () => a.chat('/cv skins'))
  if (menu) {
    a.clickWindow(18, 0, 0) // the second knife's tab: the tactical knife
    await c.sleep(700)
    a.clickWindow(6, 0, 0) // its button: use it
    await c.sleep(900)
  }
  await closeWindow(a)
  c.check('use: 外观 puts the tactical knife on key 3', c.itemId(key3(a)) === 'knife_tactical' && owned(key3(a)), c.itemId(key3(a)))
  const p2 = await saved(A, p => p.knife === 'knife_tactical')
  c.check('use: the profile has it in use', p2.knife === 'knife_tactical', p2.knife)

  // stash
  const stash = await c.openWith(a, () => a.chat('/cv stash'))
  if (stash) {
    a.clickWindow(CHEST_KEY3, 0, 0)
    await c.sleep(600)
    a.clickWindow(CHEST_KEY3, 0, 1) // shift-click: store it
    await c.sleep(600)
    // The loadout panel's key 3 (its first carried-key cell holding the knife).
    const panel = a.currentWindow ? a.currentWindow.slots.findIndex((s, i) => i < 54 && c.itemId(s) === 'knife_tactical') : -1
    const reopened = panel >= 0 ? await c.openWith(a, () => a.clickWindow(panel, 0, 0), 2000) : null
    c.check('stash: the panel\'s knife opens 外观', !!reopened && title(reopened).includes('外观'), panel)
  } else c.check('stash: the stash opens', false)
  await closeWindow(a)
  const secure = await c.openWith(a, () => a.chat('/cv secure'))
  if (secure) {
    a.clickWindow(secure.inventoryStart + 27 + 2, 0, 0)
    await c.sleep(600)
    a.clickWindow(secure.inventoryStart + 27 + 2, 0, 1)
    await c.sleep(600)
  }
  await closeWindow(a)
  const p3 = await saved(A, p => true, 3000)
  c.check('stash: neither the stash nor the secure container took the knife',
    !hasKnife(p3.stash) && !hasKnife(p3.secure) && c.itemId(key3(a)) === 'knife_tactical', `${c.itemId(key3(a))}`)

  // give
  await c.rcon(`cv give ${A} knife_machete`)
  await c.sleep(800)
  const machetes = a.inventory.slots.filter((s, i) => i !== PLAYER_KEY3 && c.itemId(s) === 'knife_machete').length
  c.check('give: /cv give of a machete puts it on key 3', c.itemId(key3(a)) === 'knife_machete' && owned(key3(a)), c.itemId(key3(a)))
  c.check('give: no machete item is left in the inventory', machetes === 0 && !a.inventory.cursor, machetes)
  const p4 = await saved(A, p => (p.knives || []).includes('knife_machete') && p.knife === 'knife_machete')
  c.check('give: the machete is unlocked and in use', (p4.knives || []).includes('knife_machete') && p4.knife === 'knife_machete', `${p4.knives} / ${p4.knife}`)

  // raid
  a.chat('/cv queue proving NORMAL SOLO')
  const landed = await c.waitFor(() => c.inRaid(a), 90000)
  c.check('raid: A lands on the proving ground', landed, a.worldName)
  if (landed) {
    await c.sleep(4000)
    c.check('raid: key 3 holds the machete in the raid', c.itemId(key3(a)) === 'knife_machete')
    const mark = a.msgs.length
    a.clickWindow(PLAYER_KEY3, 0, 0)
    c.check('raid: a click on key 3 in a raid says knives change in the lobby', !!await c.heard(a, /行动中不能换刀/, mark, 3000))
    await closeWindow(a)
    await c.rcon(`damage ${A} 500 minecraft:explosion`)
    const home = await c.waitFor(() => c.inLobby(a), 60000)
    c.check('raid: dead and back in the lobby', home, a.worldName)
    await c.sleep(2500)
    c.check('raid: the machete is back on key 3 after dying', c.itemId(key3(a)) === 'knife_machete' && owned(key3(a)), c.itemId(key3(a)))
    const p5 = await saved(A, p => p.loadout && !p.activeRaid, 6000)
    c.check('raid: the loadout after death holds no knife', !hasKnife(Object.values(p5.loadout || {})), JSON.stringify(p5.loadout))
  }

  // migrate
  const b = await c.make('Knb' + c.tag, { quiet: true })
  const B = b.username
  await c.sleep(1500)
  b.quit()
  await c.sleep(3000) // the save on quit lands
  const file = profileFile(B)
  const old = JSON.parse(fs.readFileSync(file, 'utf8'))
  old.loadout = old.loadout || {}
  old.loadout['2'] = { id: 'knife_karambit', amount: 1 }
  old.stash = (old.stash || []).concat([{ id: 'knife_machete', amount: 1 }])
  old.mailbox = (old.mailbox || []).concat([{ id: 'knife_tactical', amount: 1 }])
  old.mail = (old.mail || []).concat([{ id: 'oldmail', time: Date.now(), title: '旧信', body: '附件里有刀', money: 0, items: [{ id: 'knife_tactical', amount: 1 }], claimed: false }])
  old.presets = (old.presets || []).concat([{ name: '旧方案', slots: { 0: 'k47', 2: 'knife_karambit' }, amounts: { 0: 1, 2: 1 } }])
  delete old.knives
  delete old.knife
  fs.writeFileSync(file, JSON.stringify(old, null, 2))
  const b2 = await c.make(B, { quiet: true })
  await c.sleep(3000)
  c.check('migrate: B\'s key 3 holds the karambit from the old loadout', c.itemId(key3(b2)) === 'knife_karambit' && owned(key3(b2)), c.itemId(key3(b2)))
  const pb = await saved(B, p => (p.knives || []).length >= 3)
  const knives = pb.knives || []
  c.check('migrate: karambit, machete and tactical knife are unlocked', ['knife_karambit', 'knife_machete', 'knife_tactical'].every(k => knives.includes(k)), knives)
  c.check('migrate: the karambit is in use', pb.knife === 'knife_karambit', pb.knife)
  c.check('migrate: no knife left in the stash, mailbox, letters or loadout',
    !hasKnife(pb.stash) && !hasKnife(pb.mailbox) && !(pb.mail || []).some(m => hasKnife(m.items)) && !hasKnife(Object.values(pb.loadout || {})))
  const preset = (pb.presets || []).find(x => x.name === '旧方案')
  c.check('migrate: the preset keeps its rifle and forgets its knife', preset && preset.slots['0'] === 'k47' && !preset.slots['2'], JSON.stringify(preset))
  c.check('migrate: B is told', !!await c.heard(b2, /刀不再是物品/, 0, 6000))
  return c.finish()
}

main().catch(c.crashed)
