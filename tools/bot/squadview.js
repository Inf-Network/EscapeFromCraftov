// Squadmates glow and other squads' name tags never show (issue #216), each for the viewer alone.
// A and B (one party) and C (solo) queue for the proving ground together and land in one raid, as
// two squads. Every bot keeps what its own client was told: each entity's shared flags (the
// glowing bit is 0x40) and each team's name-tag visibility and members.
//
//   glow     A sees B glow and C not; B sees A glow; C sees neither A nor B glow
//   tags     A's client shows its own squad's tags always and C's squad's never; C's the other
//            way round
//   downed   B knocked down (RCON damage 500): A still sees B glow, crawling
//   dead     B killed while down watches A (spectator): A no longer sees B glow, and B still sees
//            C's squad's tags never and its own always
//   lobby    A and C extract: back in the lobby nobody they see glows
//
//   PORT=26611 node squadview.js     env: PORT, RCON_PORT, RCON_PASSWORD (env.js)
//
// Server config: test.enabled true (the bots, not op, queue for the proving ground); a short
// match.wait-seconds keeps it quick. Soldiers are killed so they leave the bots alone.
// Prints PASS / FAIL per check; the exit code is the number of failures (2+ when it broke).
const c = require('./common')

const GLOW = 0x40

/** Keeps what the bot's client was told about flags and teams. */
function watch (bot) {
  bot.flags = new Map()
  bot.teams = new Map()
  bot._client.on('entity_metadata', p => {
    for (const m of p.metadata || []) if (m.key === 0) bot.flags.set(p.entityId, Number(m.value))
  })
  bot._client.on('entity_destroy', p => { for (const id of p.entityIds || []) bot.flags.delete(id) })
  bot._client.on('respawn', () => bot.flags.clear())
  bot._client.on('teams', p => {
    const team = bot.teams.get(p.team) || { vis: null, players: new Set() }
    if (p.mode === 'remove') { bot.teams.delete(p.team); return }
    if (p.mode === 'add' || p.mode === 'change') team.vis = p.nameTagVisibility
    if (p.mode === 'add' || p.mode === 'join') for (const name of p.players || []) team.players.add(name)
    if (p.mode === 'leave') for (const name of p.players || []) team.players.delete(name)
    bot.teams.set(p.team, team)
  })
}

const idOf = (viewer, name) => viewer.players[name] && viewer.players[name].entity ? viewer.players[name].entity.id : null
/** Whether `viewer` sees the player `name` glow: true, false, or null if it has no such entity. */
function glows (viewer, name) {
  const id = idOf(viewer, name)
  if (id === null) return null
  return ((viewer.flags.get(id) || 0) & GLOW) !== 0
}
/** The name-tag visibility `viewer`'s client has for the team `name` is on. */
function tagsOf (viewer, name) {
  for (const [team, t] of viewer.teams) if (t.players.has(name)) return `${t.vis} (${team})`
  return 'no team'
}

async function main () {
  const a = await c.make('Sva' + c.tag, { quiet: true })
  const b = await c.make('Svb' + c.tag, { quiet: true })
  const cc = await c.make('Svc' + c.tag, { quiet: true })
  for (const bot of [a, b, cc]) watch(bot)
  const A = a.username
  const B = b.username
  const C = cc.username

  a.chat(`/cv party invite ${B}`)
  await c.sleep(800)
  b.chat('/cv party accept')
  await c.sleep(800)
  a.chat('/cv queue proving NORMAL TRIO')
  cc.chat('/cv queue proving NORMAL SOLO')
  const landed = await c.waitFor(() => c.inRaid(a) && c.inRaid(b) && c.inRaid(cc), 120000)
  c.check('setup: all three land in one raid', landed && a.worldName === b.worldName && b.worldName === cc.worldName,
    `${a.worldName} / ${b.worldName} / ${cc.worldName}`)
  if (!landed) return c.finish(2)
  await c.sleep(4000)
  await c.clearSoldiers()
  await c.clearArea(a)
  await c.tp(b, '47.5 65 94.5 0 0')
  await c.tp(cc, '49.5 65 92.5 0 0')
  await c.sleep(1500)

  // glow
  c.check('glow: A sees its squadmate B glow', glows(a, B) === true, glows(a, B))
  c.check('glow: A does not see C (another squad) glow', glows(a, C) === false, glows(a, C))
  c.check('glow: B sees A glow', glows(b, A) === true, glows(b, A))
  c.check('glow: C sees neither A nor B glow', glows(cc, A) === false && glows(cc, B) === false, `${glows(cc, A)} ${glows(cc, B)}`)

  // tags
  c.check('tags: A sees its own squad\'s tags always', tagsOf(a, B).startsWith('always'), tagsOf(a, B))
  c.check('tags: A never sees C\'s tag', tagsOf(a, C).startsWith('never'), tagsOf(a, C))
  c.check('tags: C never sees A\'s or B\'s tag', tagsOf(cc, A).startsWith('never') && tagsOf(cc, B).startsWith('never'), `${tagsOf(cc, A)} / ${tagsOf(cc, B)}`)
  c.check('tags: C sees its own tag always', tagsOf(cc, C).startsWith('always'), tagsOf(cc, C))

  // downed
  await c.rcon(`damage ${B} 500 minecraft:generic`)
  await c.sleep(1500)
  c.check('downed: A still sees B glow, down', glows(a, B) === true, glows(a, B))

  // dead
  await c.rcon(`damage ${B} 500 minecraft:explosion`)
  const dead = await c.waitFor(() => b.game.gameMode === 'spectator', 4000)
  await c.sleep(1500)
  c.check('dead: B, watching A, still never sees C\'s tag and its own squad\'s always',
    dead && tagsOf(b, C).startsWith('never') && tagsOf(b, A).startsWith('always'), `${b.game.gameMode}: ${tagsOf(b, C)} / ${tagsOf(b, A)}`)
  c.check('dead: A no longer sees B glow', glows(a, B) !== true, glows(a, B))

  // lobby
  c.check('lobby: A extracts', await c.extract(a))
  c.check('lobby: C extracts', await c.extract(cc))
  await c.sleep(2000)
  const lit = bot => [...bot.flags.entries()].filter(([, f]) => f & GLOW).map(([id]) => id)
  c.check('lobby: nobody A or C sees glows', lit(a).length === 0 && lit(cc).length === 0, `${lit(a)} / ${lit(cc)}`)
  if (!await c.waitFor(() => c.inLobby(b), 10000)) {
    b.setControlState('sneak', true)
    await c.sleep(500)
    b.setControlState('sneak', false)
  }
  return c.finish()
}

main().catch(c.crashed)
