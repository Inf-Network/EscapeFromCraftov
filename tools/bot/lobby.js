// The rebuilt hangar (#223) with one bot (a fresh account):
//
//   spawn     joining puts the bot on the pad in front of the hangar door (0.5 65 18.5).
//   stations  standing in front of each station's booth, the station opens its own menu: deploy,
//             stash, trader, market, operator, escort, collection, rank (8 different screens).
//   range     the range entrance east of the briefing table takes the bot onto its range, and the
//             leave item on key 9 brings it back to the lobby.
//
//   node lobby.js            env: PORT, RCON_PORT, RCON_PASSWORD (env.js)
//
// Server config: the defaults. The bot is made op for the teleports and deopped when done. Prints
// PASS / FAIL per check; the exit code is the number of failures (2+ when it broke).
const Vec3 = require('vec3')
const c = require('./common')

// LobbyService.STATIONS_XZ with the way each booth faces (LobbyBuilder.facing) and a word of its screen.
const STATIONS = [
  { id: 'deploy', x: 0, z: -9, face: [0, 1], word: /部署/ },
  { id: 'stash', x: -13, z: -9, face: [1, 0], word: /仓库/ },
  { id: 'trader', x: -16, z: 1, face: [1, 0], word: /商人|购买|出售|回收/ },
  { id: 'market', x: -13, z: 11, face: [1, 0], word: /交易/ },
  { id: 'operator', x: 16, z: 1, face: [-1, 0], word: /干员/ },
  { id: 'escort', x: 14, z: -12, face: [-1, 0], word: /护航/ },
  { id: 'collection', x: 13, z: 11, face: [-1, 0], word: /收藏/ },
  { id: 'rank', x: 7, z: 16, face: [0, -1], word: /排位|战绩|排行/ }
]

const title = w => c.flat(w && w.title).replace(/§./g, '')

async function main () {
  const name = 'Lb' + c.tag
  const bot = await c.make(name)
  const p = bot.entity.position
  c.check('spawn: on the pad in front of the hangar door', c.inLobby(bot) && Math.abs(p.x - 0.5) < 1 && Math.abs(p.z - 18.5) < 1 && Math.abs(p.y - 65) < 1,
    [p.x.toFixed(1), p.y.toFixed(1), p.z.toFixed(1)])
  await c.rcon(`op ${name}`)

  const titles = new Set()
  for (const s of STATIONS) {
    const cx = s.x + 0.5
    const cz = s.z + 0.5
    const vx = cx + s.face[0] * 2.5
    const vz = cz + s.face[1] * 2.5
    const yaw = -Math.atan2(cx - vx, cz - vz) * 180 / Math.PI
    await c.tp(bot, `${vx} 65 ${vz} ${yaw.toFixed(1)} 10`)
    await c.sleep(600)
    const target = bot.nearestEntity(e => e.name === 'interaction' && e.position.distanceTo(new Vec3(cx, 65, cz)) < 1.5)
    const w = target && await c.openWith(bot, () => bot.activateEntity(target), 4000)
    const t = w ? title(w) : ''
    c.check(`stations: ${s.id} opens its screen`, !!w && s.word.test(t), w ? t : (target ? 'no window' : 'no station entity there'))
    if (w) {
      titles.add(t)
      bot.closeWindow(w)
    }
    await c.sleep(500)
  }
  c.check('stations: eight different screens', titles.size === STATIONS.length, titles.size)

  // range
  const entered = await c.enterRange(bot)
  c.check('range: the entrance east of the table takes the bot onto its range', entered, bot.worldName)
  if (entered) {
    await c.sleep(1500)
    const back = await c.leaveRange(bot)
    c.check('range: the leave item brings it back to the lobby', back, bot.worldName)
  }

  await c.rcon(`deop ${name}`)
  await c.finish()
}

main().catch(c.crashed)
