// A single Minecraft interaction gives the other fixture player an entry in the post-raid history.
const assert = require('node:assert/strict')
const { execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const { setTimeout: sleep } = require('node:timers/promises')
const mineflayer = require('../bot/node_modules/mineflayer')

const [pid, viewer] = process.argv.slice(2)
assert(/^\d+$/.test(pid) && /^Gui[0-9a-f]{10}$/.test(viewer))
const port = 26666
const owner = execFileSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
assert.deepEqual(owner.split('\n').filter(line => /^[pn]/.test(line)), [`p${pid}`, `n127.0.0.1:${port}`])
const bot = mineflayer.createBot({ host: '127.0.0.1', port, version: '1.21.11', auth: 'offline',
  username: 'Peer' + randomBytes(4).toString('hex'), viewDistance: 'tiny' })
const timeout = setTimeout(() => { throw Error('Peer timed out') }, 120_000)
bot.on('kicked', reason => { throw Error(JSON.stringify(reason)) })
bot.on('messagestr', async line => {
  if (line.includes('独立测试档案')) {
    console.log('ready')
    process.stdin.once('data', () => bot.chat('/cv queue proving NORMAL'))
  }
  if (line.includes('撤离成功，已返回大厅')) bot.quit()
  if (!line.startsWith('行动 #')) return
  await sleep(1200)
  const player = bot.players[viewer]?.entity
  assert(player && player.position.distanceTo(bot.entity.position) < 3, 'Missing fixture partner')
  await bot.lookAt(player.position.offset(0, 1.3, 0), true)
  await sleep(150)
  bot.attack(player)
  console.log('contact')
  clearTimeout(timeout)
  process.stdin.pause()
})
