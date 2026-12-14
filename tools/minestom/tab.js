// Run against an already running isolated Minestom host with at least two squads and reconnects enabled.
// PORT=26144 node tools/minestom/tab.js
const assert = require('node:assert/strict')
const { randomBytes } = require('node:crypto')
const { createRequire } = require('node:module')
const { setTimeout: sleep } = require('node:timers/promises')
const fromBot = createRequire(require('node:path').resolve(__dirname, '../bot/package.json'))
const mineflayer = fromBot('mineflayer')
const port = Number(process.env.PORT || 26144)
assert([26144, 26142].includes(port), 'Use a local Minestom test port')
const prefix = 'tab' + randomBytes(4).toString('hex')
const clients = new Set()
const deployed = new WeakSet()

async function wait (check, description, timeout = 12000) {
  const deadline = Date.now() + timeout
  while (!check()) {
    if (Date.now() >= deadline) throw Error(`Timeout waiting for ${description()}`)
    await sleep(50)
  }
}

async function login (suffix) {
  const username = prefix + suffix
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
  clients.add(bot)
  bot.once('end', () => clients.delete(bot))
  bot.on('kicked', reason => console.error(username, reason))
  const lines = []
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') lines.push(line) })
  bot.expect = async (text, start = 0, timeout) => {
    const find = () => lines.slice(start).find(line => line.includes(text))
    await wait(find, () => `${username} ${text}, got ${lines.slice(start).join(' / ')}`, timeout)
    return find()
  }
  bot.ask = (command, text) => {
    const start = lines.length
    bot.chat(command)
    return bot.expect(text, start)
  }
  await bot.expect('独立测试档案')
  return bot
}

async function seat (bot) {
  const line = await bot.expect('行动 #', 0, 45000)
  const match = line.match(/行动 #(\d+) .*?小队 (\d+)/)
  assert(match, line)
  deployed.add(bot)
  return { raid: match[1], squad: match[2] }
}

// Mineflayer keeps unlisted profiles in bot.players. A missing profile must not pass as hidden.
async function checkTabs (phase, groups, lobby = []) {
  const roster = [...groups.flat(), ...lobby]
  function mismatch () {
    for (const viewer of roster) {
      assert(clients.has(viewer), `${phase} ${viewer.username} disconnected`)
      const group = groups.find(team => team.includes(viewer)) || roster
      for (const target of roster) {
        const actual = viewer.players[target.username]?.listed
        const expected = group.includes(target)
        if (actual == null || Number(actual) !== Number(expected)) {
          return `${phase} ${viewer.username} -> ${target.username} expected listed=${expected}, got ${actual}`
        }
      }
    }
  }
  await wait(() => !mismatch(), mismatch)
  console.log('PASS', phase)
}

async function run () {
  const a = await login('a')
  const b = await login('b')
  const c = await login('c')
  await checkTabs('lobby', [], [a, b, c])
  await a.ask(`/party invite ${b.username}`, '已发出邀请')
  await b.ask('/party accept', '已加入小队')
  await Promise.all([a, c].map(bot => bot.ask('/cv queue proving', '已加入匹配')))
  const [leader, mate, enemy] = await Promise.all([a, b, c].map(seat))
  assert.deepEqual(leader, mate)
  assert.equal(leader.raid, enemy.raid)
  assert.notEqual(leader.squad, enemy.squad)
  await checkTabs('opposing squads', [[a, b], [c]])

  const uuid = c.players[a.username].uuid
  a.quit()
  await wait(() => !clients.has(a) && !b.players[a.username] && !c.players[a.username], () => 'old connection removal')
  const next = await login('a')
  assert.deepEqual(await seat(next), leader)
  await checkTabs('reconnected viewer and target', [[next, b], [c]])
  assert.equal(c.players[next.username].uuid, uuid)

  const d = await login('d')
  await checkTabs('late lobby viewer sees all players', [[next, b], [c]], [d])
  await d.ask('/cv queue proving', '已加入匹配')
  assert.notEqual((await seat(d)).raid, leader.raid)
  await checkTabs('separate raids', [[next, b], [c], [d]])
  await next.ask('/cv leave confirm', '已放弃')
  deployed.delete(next)
  await checkTabs('return to lobby', [[b], [c], [d]], [next])
}

run().catch(error => { console.error(error); process.exitCode = 1 }).finally(async () => {
  // A failed run may still have lobby or queued clients alongside active seats.
  for (const bot of clients) if (bot.entity) bot.chat(deployed.has(bot) ? '/cv leave confirm' : '/cv leave')
  await sleep(500)
  for (const bot of clients) bot.quit()
})
