const assert = require('node:assert/strict')
const { setTimeout: sleep } = require('node:timers/promises')
const { createHash, randomBytes } = require('node:crypto')
const http = require('node:http')
const { createRequire } = require('node:module')
const { resolve } = require('node:path')
const fromBot = createRequire(resolve(__dirname, '../../bot/package.json'))
const mineflayer = fromBot('mineflayer')

// Disable Mineflayer's automatic acceptance. Exercise the real rewritten download URL first.
async function download (bot, packet, { host, port, sha1 }) {
  const url = new URL(packet.url)
  assert.equal(url.origin, `http://${host}:${port.bridge}`, 'Expected a PackBridge URL')
  assert.equal(packet.hash, sha1)
  assert.equal(packet.forced, false)
  const reply = result => bot._client.write('resource_pack_receive', { uuid: packet.uuid, result })
  reply(3) // accepted
  // Use a direct loopback connection with no environment proxy or redirects.
  const response = await new Promise((resolve, reject) => {
    http.get(url, { agent: false, signal: AbortSignal.timeout(15000) }, resolve).on('error', reject)
  })
  const hash = createHash('sha1')
  let bytes = 0
  for await (const chunk of response) {
    hash.update(chunk)
    bytes += chunk.length
  }
  assert.equal(response.statusCode, 200)
  assert.equal(hash.digest('hex'), sha1)
  console.log(bot.username, 'PackBridge', url.origin, response.statusCode, bytes, 'bytes', sha1)
  reply(4) // downloaded
  reply(0) // simulate a completed client reload; Mineflayer cannot render the pack
}

async function regression (env) {
  const { host, port, wait, backend } = env
  const prefix = env.event?.prefix || 'px' + randomBytes(4).toString('hex')
  const clients = []
  let failure

  function check (fn, what, timeout) {
    return wait(() => {
      if (failure) throw failure
      return fn()
    }, what, timeout)
  }

  async function login (enhanced) {
    const username = prefix + (enhanced ? 'INF' : 'MC')
    const bot = mineflayer.createBot({ host, port: port.proxy, username, auth: 'offline', version: '1.21.11',
      plugins: { resource_pack: false }, viewDistance: 'tiny', logErrors: false })
    bot.enhanced = enhanced
    clients.push(bot)
    bot.on('error', error => { failure ||= error })
    bot.on('kicked', reason => { failure ||= Error(`${username} kicked: ${JSON.stringify(reason)}`) })
    bot.on('end', reason => { failure ||= Error(`${username} disconnected: ${reason}`) })
    const lines = []
    bot.on('messagestr', (line, type) => {
      if (type === 'game_info') return
      lines.push(line)
      console.log(username, line)
    })
    bot.expect = async (text, start = 0) => {
      const find = () => lines.slice(start).find(line => line.includes(text))
      await check(find, `${username} ${text}`)
      return find()
    }
    bot.ask = (command, text) => {
      const start = lines.length
      bot.chat(command)
      return bot.expect(text, start)
    }
    bot.hello = []
    bot.states = []
    bot._client.on('custom_payload', ({ channel, data }) => {
      if (channel === 'craftov:challenge' && env.event) {
        const { sign } = require('node:crypto')
        const key = env.event.devices.get(username)
        assert.equal(data.length, 49)
        assert.equal(data.subarray(1, 17).toString('hex'), key.uuid.replaceAll('-', ''))
        const frame = Buffer.concat([Buffer.from('craftov/competition/v1\0'), data])
        bot._client.write('custom_payload', { channel: 'craftov:proof', data: sign(null, frame, key.privateKey) })
      } else if (channel === 'craftov:hello') {
        bot.hello.push([...data])
        if (enhanced && data.length === 1 && data[0] === 1) {
          bot._client.write('custom_payload', { channel, data: Buffer.from([1]) })
        }
      } else if (channel === 'craftov:state') bot.states.push([...data])
    })
    let offered = false
    let completed = false
    bot._client.on('add_resource_pack', packet => {
      if (offered) {
        failure = Error(`${username} received multiple pack offers`)
        return
      }
      offered = true
      download(bot, packet, env).then(() => { completed = true }, error => { failure = error })
    })
    if (env.event) await bot.expect('比赛设备验证通过')
    await bot.expect('Craftov 迁移测试')
    await check(() => completed, `${username} pack download`, 20000)
    await check(() => backend.read().includes(`player=${username} status=SUCCESSFULLY_LOADED`),
      `${username} pack acknowledgement on Minestom`)
    assert.deepEqual(bot.hello, [[1]])
    assert.deepEqual(bot.states, enhanced ? [[0]] : [])
    return bot
  }

  async function extract (bot) {
    const { x, z } = bot.entity.position
    await bot.look(Math.atan2(x - 8.5, z - 8.5), 0, true)
    bot.setControlState('forward', true)
    try {
      await check(() => Math.hypot(bot.entity.position.x - 8.5, bot.entity.position.z - 8.5) < 1.2, 'walking to exit')
    } finally {
      bot.clearControlStates()
    }
    if (bot.enhanced) {
      await check(() => bot.states.length >= 6, 'INF extraction countdown', 2500)
      assert.deepEqual(bot.states.at(-1), [3])
    }
    await bot.expect('撤离成功')
    await bot.ask('/cv status', '大厅')
  }

  try {
    const plain = await login(false)
    const inf = await login(true)
    if (env.identity) {
      await plain.ask('/cv identity', '群组身份 · default · 普通玩家')
      await plain.ask('/cv instances', '没有查看对局统计的权限')
      plain.chat('prefix-check')
      await inf.expect(`[Local] ${plain.username} » prefix-check`)
      env.gateway.child.stdin.write(`lpv user ${inf.username} permission set craftov.admin true\n`)
      await sleep(21000)
      await inf.ask('/cv identity', '群组身份 · default · 管理员')
      await inf.ask('/cv instances', '活动对局')
      await plain.ask('/cv instances', '没有查看对局统计的权限')
      console.log('PASS LuckPerms prefix, permission refresh and separation')
    } else {
      await plain.ask('/cv identity', '使用普通玩家权限')
      await plain.ask('/cv instances', '没有查看对局统计的权限')
    }
    for (const bot of clients) {
      await bot.ask('/cv queue proving NORMAL', '已加入匹配')
      await bot.ask('/cv status', '匹配中')
      assert.deepEqual(bot.states, bot === inf ? [[0], [1]] : [])
      await bot.ask('/cv cancel', '已取消匹配')
      await bot.ask('/cv status', '大厅')
      assert.deepEqual(bot.states, bot === inf ? [[0], [1], [0]] : [])
    }
    await Promise.all(clients.map(bot => bot.ask('/cv queue proving NORMAL', '已加入匹配')))
    const seats = await Promise.all(clients.map(async bot => {
      const line = await bot.expect('行动 #')
      const seat = line.match(/行动 #(\d+) .*?小队 (\d+)/)
      assert(seat, line)
      await bot.ask('/cv status', `行动 #${seat[1]}`)
      return seat
    }))
    assert.equal(seats[0][1], seats[1][1])
    assert.notEqual(seats[0][2], seats[1][2])
    assert.deepEqual(inf.states, [[0], [1], [0], [1], [2]])
    await Promise.all(clients.map(extract))
    await check(() => backend.read().includes(`Closed raid ${seats[0][1]}`), 'instance cleanup')
    for (const bot of clients) {
      console.log(bot.username, 'hello', JSON.stringify(bot.hello), 'state', JSON.stringify(bot.states))
    }
    assert.deepEqual(plain.states, [])
    assert.deepEqual(inf.states, [[0], [1], [0], [1], [2], [3], [0]])
    console.log('Both clients extracted, instance closed, pack acknowledgements and INF v1 states confirmed')
  } finally {
    for (const bot of clients) bot.quit()
  }
}

module.exports = { regression }
