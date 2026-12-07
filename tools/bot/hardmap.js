// The hard map 赤渊地热站 (chiyuan, #222) with one bot (a fresh account):
//
//   normal    /cv queue chiyuan NORMAL is refused with the difficulties it does have; nothing queued.
//   menu      on the deploy screen, with the map chosen: no 常规 card (slot 20 empty), 机密 and 绝密 in
//             their usual slots (22, 24), and the chosen difficulty moved up to 机密.
//   secret    /cv queue chiyuan SECRET (gear over the 绝密 bar) is accepted, then cancelled.
//   lands     /cv queue chiyuan CONFIDENTIAL lands the bot on the map, within 4 blocks of a spawn point.
//   soldiers  every soldier post is manned (at 机密 a post's count is its soldiers), the overseer and
//             his four guards are there besides, and the patrols and guards carry guns of gear level
//             2 (one up from 机密's 1).
//   search    a container from the map file opens.
//   keycard   the vault door stays shut without its card, and opens with it.
//   lever     the substation's lever opens the drain: standing in it takes the bot out (switch
//             countdown), back in the lobby.
//
//   node hardmap.js            env: PORT, RCON_PORT, RCON_PASSWORD, SERVER_DIR (env.js)
//
// Server config: test.enabled may be on or off (the bot is made op only for the checks that need
// a teleport, and deopped at the end). A short match.wait-seconds keeps it quick. Prints PASS / FAIL
// per check; the exit code is the number of failures (2+ when it broke).
const fs = require('fs')
const path = require('path')
const Vec3 = require('vec3')
const c = require('./common')

const MAP = 'chiyuan'
const GEAR2 = ['m4c', 'scr', 'v57', 'kl7', 'dm14']
const VAULT_DOOR = new Vec3(92, 59, 100)
const LEVER = new Vec3(168, 66, 115)
const DRAIN = '178.5 65 148.5'

function mapFile () {
  return fs.readFileSync(path.join(c.env.DATA, 'maps', MAP + '.yml'), 'utf8')
}

/** The [x, y, z] of each entry of a list section of the map file (spawns, containers ...). */
function points (section) {
  const text = mapFile().split('\n' + section + ':')[1] || ''
  const body = text.split(/\n[a-z-]+:/)[0]
  return body.split('\n- ').slice(1).map(block => ['x', 'y', 'z'].map(a => Number((block.match(new RegExp(`(?:^|\\n)\\s*${a}: (-?[\\d.]+)`)) || [])[1])))
}

const title = w => c.flat(w && w.title).replace(/§./g, '')
/** Everything a stack says about itself (its name and lore are in its components), to match text against. */
const itemName = i => i ? JSON.stringify(i.components || i.nbt || i.customName || i.name) : ''

async function main () {
  const name = 'Hm' + c.tag
  const bot = await c.make(name)
  await c.rcon(`cv give ${name} armor_6 1`)
  await c.sleep(1500)

  // normal
  let mark = bot.msgs.length
  bot.chat(`/cv queue ${MAP} NORMAL SOLO`)
  const refused = await c.heard(bot, /不开放/, mark, 4000)
  c.check('normal: queueing for 常规 is refused, naming 机密 and 绝密', !!refused && /机密/.test(refused) && /绝密/.test(refused), refused)
  c.check('normal: nothing was queued', !(await c.heard(bot, /开始匹配/, mark, 1500)))

  // menu
  const deploy = await c.openWith(bot, () => bot.chat('/cv deploy chest'))
  c.check('menu: the deploy screen opens', !!deploy, deploy && title(deploy))
  if (deploy) {
    const card = deploy.slots.findIndex((s, i) => i < 18 && /赤渊地热站/.test(itemName(s)))
    c.check('menu: 赤渊地热站 has a card, saying it is 机密 and 绝密 only', card >= 0, card)
    if (card >= 0) {
      await bot.clickWindow(card, 0, 0)
      await c.sleep(800)
      const w = bot.currentWindow
      const names = [20, 22, 24].map(i => itemName(w.slots[i]))
      const seen = names.map(n => !n ? 'empty' : (/▶/.test(n) ? '▶ ' : '') + ((n.match(/常规|机密|绝密/) || ['?'])[0]))
      c.check('menu: no 常规 card, 机密 and 绝密 in their slots', !w.slots[20] && /机密/.test(names[1]) && /绝密/.test(names[2]), seen)
      c.check('menu: the chosen difficulty moved up to 机密', /▶/.test(names[1]) && !/▶/.test(names[2]), seen)
    }
    bot.closeWindow(bot.currentWindow || deploy)
    await c.sleep(500)
  }

  // secret
  mark = bot.msgs.length
  bot.chat(`/cv queue ${MAP} SECRET SOLO`)
  const secret = await c.heard(bot, /开始匹配/, mark, 4000)
  c.check('secret: queueing for 绝密 is accepted', !!secret && /绝密/.test(secret), secret)
  bot.chat('/cv leave')
  await c.sleep(1000)

  // lands
  mark = bot.msgs.length
  bot.chat(`/cv queue ${MAP} CONFIDENTIAL SOLO`)
  const landed = await c.waitFor(() => c.inRaid(bot), 150000)
  c.check('lands: the bot is in a 赤渊地热站 raid', landed, bot.worldName)
  if (!landed) return c.finish(2)
  await c.sleep(9000) // the insertion camera
  const at = bot.entity.position
  const spawns = points('spawns')
  const nearest = Math.min(...spawns.map(p => Math.hypot(p[0] - at.x, p[2] - at.z)))
  c.check('lands: on one of the map\'s spawn points', nearest < 4, { at: [at.x.toFixed(1), at.y.toFixed(1), at.z.toFixed(1)], nearest: nearest.toFixed(1) })
  await c.rcon(`op ${name}`)
  await c.rcon(`effect give ${name} minecraft:resistance 600 4 true`)

  // soldiers: the raid's count from cv raids (cv ai's list is longer than one RCON packet), the posts' from the map file
  const posts = (mapFile().split('\nai:')[1] || '').split(/\n[a-z-]+:/)[0].match(/count: (\d+)/g).map(m => Number(m.slice(7))).reduce((a, b) => a + b, 0)
  const row = (await c.rcon('cv raids')).split('\n').find(l => l.includes('赤渊地热站')) || ''
  const count = Number((row.match(/AI (\d+)/) || [])[1])
  c.check('soldiers: every post manned (at 机密, one soldier a count), plus the overseer and his 4 guards', count >= posts + 5, { posts, count })
  const list = (await c.rcon('cv ai')).split('\n')
  const soldiers = list.filter(l => / [0-9a-f]{8}-[0-9a-f]{4}-/.test(l))
  let wrong = []
  let looked = 0
  for (const line of soldiers) {
    if (!/ (patrol|guard) /.test(line) || line.includes('熔核主管') || line.includes('深井守卫长')) continue
    const uuid = line.trim().split(' ').pop()
    const out = await c.rcon(`data get entity ${uuid} equipment.mainhand.components."minecraft:custom_data"`)
    const id = (out.match(/"craftov:id":\s*"([a-z0-9_]+)"/) || out.match(/craftov:id":"([a-z0-9_]+)/) || [])[1]
    if (!id) continue
    looked++
    if (!GEAR2.includes(id)) wrong.push(id)
    if (looked >= 20) break
  }
  c.check('soldiers: patrols and guards carry gear-level-2 guns (one up from 机密)', looked > 5 && wrong.length === 0, { looked, wrong })
  await c.clearSoldiers()

  // search
  const boxes = points('containers').filter(p => p.every(Number.isFinite))
  const box = boxes.find(p => p[1] === 65) || boxes[0]
  await c.tp(bot, `${box[0]} ${box[1]} ${box[2] + 1.2} 180 20`)
  await c.sleep(1500)
  const target = bot.nearestEntity(e => e.name === 'interaction' && e.position.distanceTo(new Vec3(box[0], box[1], box[2])) < 2)
  const loot = target && await c.openWith(bot, () => bot.activateEntity(target), 5000)
  c.check('search: a container opens', !!loot, loot ? title(loot) : (target ? 'no window' : 'no container at ' + box))
  if (loot) bot.closeWindow(loot)
  await c.sleep(800)

  // keycard
  await c.tp(bot, `${VAULT_DOOR.x + 0.5} ${VAULT_DOOR.y} ${VAULT_DOOR.z - 0.5} 0 0`)
  await c.sleep(1200)
  const isOpen = () => { const b = bot.blockAt(VAULT_DOOR); return !!b && b.getProperties().open === true }
  const door = bot.blockAt(VAULT_DOOR)
  c.check('keycard: the vault door is an iron door', !!door && door.name === 'iron_door', door && door.name)
  mark = bot.msgs.length
  if (door) await bot.activateBlock(door)
  const locked = await c.heard(bot, /门被锁住了，需要/, mark, 3000)
  c.check('keycard: without its card it stays shut and names the card', !!locked && locked.includes('深层金库门禁卡') && !isOpen(), locked)
  await c.rcon(`cv give ${name} key_cy_vault`)
  await c.waitFor(() => c.carried(bot, 'key_cy_vault') > 0, 3000)
  mark = bot.msgs.length
  if (door) await bot.activateBlock(bot.blockAt(VAULT_DOOR))
  const unlocked = await c.heard(bot, /已解锁/, mark, 3000)
  c.check('keycard: with the card it opens', !!unlocked && await c.waitFor(isOpen, 2000), unlocked)

  // lever
  await c.tp(bot, `${LEVER.x + 0.5} ${LEVER.y - 1} ${LEVER.z - 1.5} 0 30`)
  await c.sleep(1200)
  const lever = bot.blockAt(LEVER)
  c.check('lever: the substation has its lever', !!lever && lever.name === 'lever', lever && lever.name)
  if (lever) await bot.activateBlock(lever)
  await c.sleep(1500)
  const hud = await c.rcon(`cv hud ${name}`)
  c.check('lever: the raid says the substation lever was pulled', /已被拉下|变电站电闸/.test(hud), hud.split('\n').slice(0, 4).join(' / '))
  const before = bot.worldChanges
  await c.rcon(`execute as ${name} at @s run tp @s ${DRAIN}`)
  const out = await c.waitFor(() => bot.worldChanges > before && c.inLobby(bot), 100000)
  c.check('lever: standing in the drain takes the bot out', out, bot.worldName)

  await c.rcon(`deop ${name}`)
  await c.finish()
}

main().catch(c.crashed)
