// Run against the isolated exported-map host described in docs/migration/inf-ui.md.
const assert = require('node:assert/strict')
const { createRequire } = require('node:module')
const { randomBytes } = require('node:crypto')
const { setTimeout: sleep } = require('node:timers/promises')
const fromBot = createRequire(require('node:path').resolve(__dirname, '../bot/package.json'))
const mineflayer = fromBot('mineflayer')
const clients = []
const tag = 'Hu' + randomBytes(2).toString('hex')
let failure

async function wait (check, what) {
  const deadline = Date.now() + 14000
  while (!check()) {
    if (failure) throw failure
    if (Date.now() >= deadline) throw Error('Timeout waiting for ' + what)
    await sleep(40)
  }
}

async function login (suffix, mode) {
  const bot = mineflayer.createBot({ username: tag + suffix, host: '127.0.0.1', port: 26225,
    auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
  clients.push(bot)
  const lines = []
  bot.samples = []
  bot.phases = []
  bot.nativeBars = new Set()
  bot.panel = false
  bot.rows = []
  bot._client.on('scoreboard_objective', packet => {
    if (packet.name === 'craftov_status') bot.panel = packet.action !== 1
  })
  bot._client.on('scoreboard_score', packet => {
    if (packet.scoreName === 'craftov_status') bot.rows.push(JSON.stringify(packet))
  })
  bot.offers = 0
  bot.stops = 0
  bot.on('error', error => { failure = error })
  bot.on('kicked', reason => { failure = Error(JSON.stringify(reason)) })
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') lines.push(line) })
  bot._client.on('add_resource_pack', ({ uuid }) => bot._client.write('resource_pack_receive', { uuid, result: 1 }))
  bot._client.on('boss_bar', p => {
    if (p.action === 0) bot.nativeBars.add(p.entityUUID)
    if (p.action === 1) bot.nativeBars.delete(p.entityUUID)
  })
  bot._client.on('action_bar', packet => { bot.strip = JSON.stringify(packet) })
  const send = (channel, version) => bot._client.write('custom_payload', { channel, data: Buffer.from([version]) })
  bot._client.on('custom_payload', ({ channel, data }) => {
    if (channel === 'craftov:hello' && mode !== 'vanilla') send(channel, 1)
    if (channel === 'craftov:state') bot.phases.push(data[0])
    if (channel === 'craftov:hud_offer') {
      if (data[0] === 0) { bot.stops++; return }
      bot.offers++
      if (mode === 'current' || mode === 'silent') send('craftov:hud_ack', 1)
      if (mode === 'current') send('craftov:hud_caps', 2)
    }
    if (channel === 'craftov:hud') {
      bot.samples.push(data)
      if (mode === 'current' && bot.samples.length % 4 === 0) send('craftov:hud_ack', 1)
    }
  })
  bot.ask = async (command, expected) => {
    const mark = lines.length
    bot.chat(command)
    await wait(() => lines.slice(mark).some(s => s.includes(expected)), expected)
  }
  bot.raid = () => lines.find(s => s.includes('行动 #'))?.match(/行动 #\d+/)?.[0]
  await wait(() => lines.some(s => s.includes('独立测试档案')), 'login')
  return bot
}

async function run () {
  const a = await login('A', 'current')
  const b = await login('B', 'legacy')
  const c = await login('C', 'vanilla')
  const d = await login('D', 'silent')
  await a.ask(`/party invite ${b.username}`, '已发出邀请')
  await b.ask('/party accept', '已加入小队')
  await Promise.all([a, c, d].map(p => p.ask('/cv queue rustport NORMAL', '已加入匹配')))
  await wait(() => clients.every(p => p.raid()) && a.samples.length >= 2 && d.samples.length >= 2, 'mixed lobby')
  assert.equal(new Set(clients.map(p => p.raid())).size, 1)
  assert.equal(a.nativeBars.size, 0)
  assert.equal(d.nativeBars.size, 0)
  assert.equal(b.nativeBars.size, 1)
  assert.equal(c.nativeBars.size, 1)
  assert(!a.panel && !d.panel && b.panel && c.panel)
  assert(b.rows.some(row => row.includes('生命')))
  assert(b.rows.some(row => row.includes(a.username)))
  assert(!c.rows.some(row => row.includes(a.username)))
  assert.equal(c.offers, 0)
  assert.equal(b.offers, 1)
  assert.match(b.strip, new RegExp(a.username))
  assert(!a.strip?.includes(b.username))
  assert(!c.strip.includes(a.username))
  const sample = a.samples.at(-1)
  assert.equal(sample[0], 2)
  assert.equal(d.samples.at(-1)[0], 1)
  assert(sample.includes('掠步') && sample.includes('掠影'))
  assert.equal(sample.at(-1), 100)
  assert(sample.includes('锈港') && sample.includes(b.username))
  assert(!sample.includes(c.username) && !sample.includes(d.username))
  assert(!d.samples.at(-1).includes(a.username))
  console.log('PASS mixed clients in the same raid, no redundant native bars, squad-only data')
  b.quit()
  await wait(() => a.samples.at(-1).includes('断线'), 'offline teammate')
  assert.equal(a.samples.at(-1).at(-1), 255)
  await sleep(350)
  const again = await login('B', 'vanilla')
  await wait(() => again.nativeBars.size === 1 && !a.samples.at(-1).includes('断线'), 'reconnected teammate')
  await wait(() => d.nativeBars.size === 1, 'native fallback on missed renewals')
  const count = d.samples.length
  const live = a.samples.length
  await sleep(750)
  assert.equal(d.stops, 1)
  assert.equal(a.stops, 0)
  assert(d.panel && !a.panel && again.panel)
  assert.equal(d.samples.length, count)
  assert(a.samples.length > live)
  assert.equal(a.nativeBars.size, 0)
  assert.equal(b.samples.length + c.samples.length + again.samples.length, 0)
  assert.deepEqual(c.phases, [])
  assert.deepEqual(b.phases, [0, 1, 2])
  console.log('PASS reconnect, independent timeouts, vanilla and 1.1 compatibility')
  await Promise.all([a, again, c, d].map(p => p.ask('/cv leave confirm', '已放弃')))
  const end = a.samples.length
  await sleep(600)
  assert.equal(a.samples.length, end)
  assert.equal(a.phases.at(-1), 0)
  assert([again, c, d].every(p => p.nativeBars.size === 0 && !p.panel))
  console.log('PASS final phase, no stale samples or boss bars in lobby')
  const offers = d.offers
  await d.ask('/cv queue proving NORMAL', '行动 #')
  await wait(() => d.offers > offers && d.samples.length > count, 'HUD handshake retried on next raid')
  await d.ask('/cv leave confirm', '已放弃')
  console.log('PASS lease expiry does not permanently disable later HUD sessions')
}
run().catch(error => { console.error(error); process.exitCode = 1 }).finally(() => {
  for (const bot of clients) if (!bot.ended) bot.quit()
})
