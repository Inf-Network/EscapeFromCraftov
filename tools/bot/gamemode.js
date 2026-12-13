// Staff may switch game mode mid-raid and keep their guns: one bot alone in a proving-ground raid,
// holding an M4C, is put in survival, then creative, then back in adventure; in each mode Q reloads
// the gun (it fires afterwards) and a left click fires it. Spectator mode still cannot.
//   PORT=26711 RCON_PORT=26721 node gamemode.js
const c = require('./common')

;(async () => {
  const a = await c.make('Gm' + c.tag)
  a.chat('/cv queue proving NORMAL SOLO')
  c.check('lands in a raid', await c.waitFor(() => c.inRaid(a), 120000), a.worldName)
  await c.sleep(5000) // landing protection
  await c.rcon(`cv give ${a.username} m4c`)
  await c.sleep(800)
  const slot = c.hotbar(a, 'm4c')
  if (slot >= 0) a.setQuickBarSlot(slot)
  await c.sleep(1200) // the draw
  await a.look(a.entity.yaw, 0, true)

  const fires = async () => {
    const from = a.reports.length
    for (let i = 0; i < 3 && c.roundsSince(a, from) === 0; i++) {
      await c.pullTrigger(a)
      await c.sleep(600)
    }
    return c.roundsSince(a, from)
  }
  for (const mode of ['survival', 'creative', 'adventure']) {
    await c.rcon(`gamemode ${mode} ${a.username}`)
    await c.sleep(1000)
    c.dropKey(a) // reload
    await c.sleep(6500)
    const n = await fires()
    c.check(`${mode}: reloads and fires`, n >= 1, `${n} rounds heard`)
  }
  await c.rcon(`gamemode spectator ${a.username}`)
  await c.sleep(1000)
  const n = await fires()
  c.check('spectator: cannot fire', n === 0, `${n} rounds heard`)
  await c.rcon(`gamemode adventure ${a.username}`)
  await c.sleep(500)
  await c.extract(a).catch(() => {})
  await c.finish()
})().catch(c.crashed)
