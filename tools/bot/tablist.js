// Tab list and chat by place (raid/RaidTabList, raid/RaidChat): A and B queue as a party, D alone
// for the same map, so they land in one raid as enemies; C stays in the lobby.
//   in the raid   A's tab lists B only, D's lists nobody; A's chat reaches B, not C or D
//   in the lobby  C's tab lists everyone, raids included; C's chat reaches neither A nor D
//   after A extracts, A's tab lists C again
// Works with vanilla chat or TrChat (whose Normal channel needs the Send script from the README;
// mineflayer shows only the "Name: " prefix of TrChat lines, so lobby lines are matched by that).
//   PORT=26711 RCON_PORT=26721 node tablist.js
const c = require('./common')

const listed = (bot, other) => !!bot.players[other.username] && !!bot.players[other.username].listed

;(async () => {
  const [a, b, cc, d] = await Promise.all(['a', 'b', 'c', 'd'].map(s => c.make('Tl' + c.tag + s)))
  a.chat(`/cv party invite ${b.username}`)
  await c.sleep(800)
  b.chat('/cv party accept')
  await c.sleep(800)
  a.chat('/cv queue proving NORMAL TRIO')
  d.chat('/cv queue proving NORMAL SOLO')
  const landed = await c.waitFor(() => c.inRaid(a) && c.inRaid(b) && c.inRaid(d), 120000)
  c.check('A, B and D land in one raid', landed && a.worldName === b.worldName && b.worldName === d.worldName, `${a.worldName} / ${b.worldName} / ${d.worldName}`)
  if (!landed) return c.finish(2)
  await c.sleep(2000)

  c.check('A lists B', listed(a, b))
  c.check('A does not list enemy D', !listed(a, d))
  c.check('A does not list C in the lobby', !listed(a, cc))
  c.check('D lists nobody', !listed(d, a) && !listed(d, b) && !listed(d, cc))
  c.check('C in the lobby lists A, B and D', listed(cc, a) && listed(cc, b) && listed(cc, d))

  const word = 'sq' + c.tag
  a.chat(word)
  await c.sleep(2500)
  c.check('B gets A\'s squad line', b.msgs.some(m => m.includes('[小队]') && m.includes(word)), b.msgs.slice(-2))
  c.check('C in the lobby does not', !cc.msgs.some(m => m.includes(word)), cc.msgs.slice(-2))
  c.check('enemy D does not', !d.msgs.some(m => m.includes(word)), d.msgs.slice(-2))

  cc.chat('lobby' + c.tag)
  await c.sleep(2500)
  const fromC = m => m.includes(cc.username + ': ') || m.includes('<' + cc.username + '>')
  c.check('B and C: C gets its own lobby line', cc.msgs.some(fromC), cc.msgs.slice(-2))
  c.check('A and D in the raid do not get it', !a.msgs.some(fromC) && !d.msgs.some(fromC), [a.msgs.slice(-2), d.msgs.slice(-2)])

  await c.extract(a).catch(() => {})
  await c.sleep(2000)
  c.check('A back in the lobby lists C and the raid', listed(a, cc) && listed(a, d))
  await c.extract(b).catch(() => {})
  await c.extract(d).catch(() => {})
  await c.finish()
})().catch(c.crashed)
