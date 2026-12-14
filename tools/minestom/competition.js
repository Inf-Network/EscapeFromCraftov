// Temporary event roster and test clients. No credentials or config files from real players.
const assert = require('node:assert/strict')
const { createRequire } = require('node:module')
const { randomBytes, generateKeyPairSync, sign } = require('node:crypto')
const { spawn } = require('node:child_process')
const fs = require('node:fs')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const load = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = load('mineflayer')
const { nameToMcOfflineUUID } = load('minecraft-protocol/src/datatypes/uuid')
const port = 26185
const prefix = 'Event' + randomBytes(4).toString('hex')
const name = prefix + 'A'
const roster = nameToMcOfflineUUID(name)
const keys = generateKeyPairSync('ed25519')
const temp = fs.mkdtempSync(path.join(root, 'build/event-'))
const file = path.join(temp, 'roster')
fs.writeFileSync(file, `${roster} ${keys.publicKey.export({ type: 'spki', format: 'der' }).toString('base64')}\n`)
const child = spawn(path.join(root, 'platform/minestom/build/install/craftov/bin/craftov'), [], {
  cwd: temp, env: { PATH: process.env.PATH, HOME: temp, LANG: 'en_US.UTF-8', CRAFTOV_AUTH: 'local',
    CRAFTOV_PORT: String(port), CRAFTOV_TOURNAMENT_ROSTER: file, CRAFTOV_WAIT_SECONDS: '2' }
})
let logs = ''
let closed = false
child.once('close', () => { closed = true })
for (const stream of [child.stdout, child.stderr]) stream.on('data', chunk => { logs = (logs + chunk).slice(-4096) })
const bots = []
async function wait (check, label, ms = 20000) {
  const deadline = Date.now() + ms
  while (!check()) {
    if (closed || Date.now() > deadline) throw Error(label + '\n' + logs)
    await sleep(50)
  }
}
function login (username, enhanced) {
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, version: '1.21.11', username, auth: 'offline', viewDistance: 'tiny' })
  bots.push(bot)
  bot.lines = []
  bot.on('messagestr', s => bot.lines.push(s))
  bot.on('kicked', reason => { bot.kickMessage = JSON.stringify(reason) })
  bot.on('end', () => { bot.ended = true })
  bot.on('error', e => console.error(e.message))
  bot._client.on('custom_payload', payload => {
    if (!enhanced) return
    if (payload.channel === 'craftov:hello') {
      bot._client.write('custom_payload', { channel: 'craftov:hello', data: Buffer.from([1]) })
    } else if (payload.channel === 'craftov:challenge') {
      assert.equal(payload.data.length, 49)
      const bytes = Buffer.concat([Buffer.from('craftov/competition/v1\0', 'ascii'), payload.data])
      bot._client.write('custom_payload', { channel: 'craftov:proof', data: sign(null, bytes, keys.privateKey) })
    }
  })
  return bot
}
async function run () {
  await wait(() => logs.includes(`127.0.0.1:${port} maps=`), 'startup')
  const guest = login(prefix + 'B', true)
  const vanilla = login(name, false)
  await wait(() => guest.ended && vanilla.ended, 'roster and timeout')
  assert.match(guest.kickMessage, /未列入/)
  assert.match(vanilla.kickMessage, /验证超时/)
  assert.deepEqual(fs.readdirSync(path.join(temp, 'competition/minestom-data/players')), [])
  console.log('PASS unregistered and vanilla clients do not enter the game or create profiles')
  const participant = login(name, true)
  await wait(() => participant.lines.some(line => line.includes('独立测试档案')), 'approved device')
  participant.chat('/cv queue proving NORMAL')
  await wait(() => participant.lines.some(line => line.includes('行动 #')), 'event raid')
  participant.chat('/cv leave confirm')
  await wait(() => participant.lines.some(line => line.includes('已放弃')), 'lobby')
  assert(!fs.existsSync(path.join(temp, 'minestom-data')), 'event wrote to the ordinary account directory')
  console.log('PASS enrolled device, account loading, event raid and settlement')
}
run().catch(err => { console.error(err); process.exitCode = 1 }).finally(async () => {
  for (const bot of bots) if (!bot.ended) bot.quit()
  await sleep(300)
  if (!closed) child.stdin.end('stop\n')
  for (let i = 0; i < 100 && !closed; i++) await sleep(100)
  if (closed) fs.rmSync(temp, { recursive: true, force: true })
  else { child.kill('SIGTERM'); process.exitCode = 1 }
})
