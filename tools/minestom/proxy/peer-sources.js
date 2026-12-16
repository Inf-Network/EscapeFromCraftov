// Five temporary sound sources for peer_mix.py. Only the listener runs a graphical client.
const { createRequire } = require('node:module')
const { randomBytes } = require('node:crypto')
const { setTimeout: sleep } = require('node:timers/promises')
const { execFileSync } = require('node:child_process')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const root = path.resolve(__dirname, '../../..')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const pid = Number(process.argv[2])
const folder = fs.realpathSync(process.argv[3])
const port = 27910
const sources = []
let failure

async function wait (predicate, label) {
  for (let i = 0; i < 650; i++) {
    if (failure) throw failure
    if (predicate()) return
    await sleep(40)
  }
  throw Error(label)
}
function verify () {
  const info = execFileSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  assert.deepEqual(info.split('\n').filter(v => /^[np]/.test(v)), [`p${pid}`, `n127.0.0.1:${port}`])
  const cwd = execFileSync('lsof', ['-a', '-p', String(pid), '-d', 'cwd', '-Fn'], { encoding: 'utf8' })
  assert(cwd.split('\n').includes(`n${folder}`))
}
async function main () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  assert(/^client-audio-[a-z0-9_-]+\/(inf|vanilla)\/server$/.test(path.relative(path.join(root, 'build'), folder)))
  verify()
  const { spawns } = JSON.parse(fs.readFileSync(path.join(folder, 'content/maps/proving.yml')))
  assert.equal(spawns.length, 6)
  for (const _ of spawns.slice(1)) {
    verify()
    const username = 'MixB' + randomBytes(4).toString('hex')
    const bot = mineflayer.createBot({ host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', username, viewDistance: 5 })
    sources.push(bot)
    bot.lines = []
    bot.on('messagestr', text => bot.lines.push(text))
    bot.on('kicked', reason => { failure = Error(JSON.stringify(reason)) })
    bot.on('error', error => { failure = error })
    bot._client.once('add_resource_pack', p => bot._client.write('resource_pack_receive', { uuid: p.uuid, result: 1 }))
    await wait(() => bot.lines.some(line => line.includes('独立测试档案')), 'temporary profile')
  }
  fs.writeFileSync(path.join(folder, 'ready'), '1', { flag: 'wx' })
  await wait(() => fs.existsSync(path.join(folder, 'queue')), 'listener queue')
  for (const bot of sources) {
    bot.chat('/cv queue proving NORMAL solo')
    await wait(() => bot.lines.some(s => s.includes('已加入匹配')), 'source queue')
  }
  await wait(() => sources.every(b => b.lines.some(s => s.includes('行动 #1 · proving'))), 'same raid')
  await sleep(3500)
  for (const [i, bot] of sources.entries()) {
    const expected = spawns[i + 1]
    const pos = bot.entity.position
    assert(Math.hypot(pos.x - expected.x, pos.y - expected.y, pos.z - expected.z) < 0.2)
    await bot.look(0, 0.75, true)
  }
  await sleep(1000)
  for (const [i, bot] of sources.entries()) {
    if (failure) throw failure
    fs.writeFileSync(path.join(folder, 'event-' + i), '1', { flag: 'wx' })
    bot.swingArm('right')
    await sleep(2700)
  }
  if (failure) throw failure
}
main().catch(error => {
  console.error(error, sources.map(b => b.lines.slice(-4)))
  process.exitCode = 1
}).finally(() => sources.forEach(b => b.quit()))
