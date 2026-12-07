// Raid chat goes to the squad only (raid/RaidChat): A, alone in a proving-ground raid, says a line;
// A sees it marked [小队]; B and C in the lobby see nothing of it. Then B says a line in the lobby:
// C sees it, A in the raid does not. (With TrChat installed its Normal channel needs the Send
// script from the README for the second half.)
//   PORT=26711 RCON_PORT=26721 node raidchat.js
const c = require('./common')

;(async () => {
  const [a, b, cc] = await Promise.all(['Rc' + c.tag + 'a', 'Rc' + c.tag + 'b', 'Rc' + c.tag + 'c'].map(n => c.make(n)))
  a.chat('/cv queue proving NORMAL SOLO')
  c.check('A lands in a raid', await c.waitFor(() => c.inRaid(a), 120000), a.worldName)
  await c.sleep(3000)
  const word = 'raidline' + c.tag
  a.chat(word)
  await c.sleep(2500)
  c.check('A sees its own line as squad chat', a.msgs.some(m => m.includes('[小队]') && m.includes(word)), a.msgs.slice(-3))
  c.check('B in the lobby does not see it', !b.msgs.some(m => m.includes(word)), b.msgs.slice(-3))
  c.check('C in the lobby does not see it', !cc.msgs.some(m => m.includes(word)), cc.msgs.slice(-3))
  const lobby = 'lobbyline' + c.tag
  b.chat(lobby)
  await c.sleep(2500)
  c.check('C in the lobby sees the lobby line', cc.msgs.some(m => m.includes(lobby)), cc.msgs.slice(-3))
  c.check('A in the raid does not see the lobby line', !a.msgs.some(m => m.includes(lobby)), a.msgs.slice(-3))
  await c.extract(a).catch(() => {})
  await c.finish()
})().catch(c.crashed)
