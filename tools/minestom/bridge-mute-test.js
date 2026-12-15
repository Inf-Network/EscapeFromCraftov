// Offline backend only. Each run owns its temporary profiles, test bridge key and listener.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { createHmac, randomBytes } = require('node:crypto')
const fs = require('node:fs')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const fromBot = require('node:module').createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const launcher = path.join(root, 'platform/minestom/build/install/craftov/bin/craftov')
const host = '127.0.0.1'
const port = 27161
const channel = 'craftov:identity'
const pending = '群组身份尚未确认或已过期，暂时无法发言，请稍后重试。'
const muted = '当前无法发言。'
const confirmed = '群组身份 · local · 普通玩家'
let interrupted
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })

function listener () {
  const result = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (result.error || result.stderr || ![0, 1].includes(result.status)) throw result.error || Error(result.stderr)
  return result.stdout.split('\n').filter(line => /^[pn]/.test(line))
}

// The fixture uses only ASCII fields. Check the backend, account and signature of every challenge.
function reply (key, bot, request, silence) {
  const tag = body => createHmac('sha256', key).update(body).digest()
  const utf = text => Buffer.concat([Buffer.from([0, text.length]), Buffer.from(text)])
  const header = Buffer.concat([Buffer.from([1, 0]), utf('craftov-test'), Buffer.from(bot._client.uuid.replaceAll('-', ''), 'hex')])
  const body = Buffer.from(request.subarray(0, -32))
  assert.equal(body.length, header.length + 16)
  assert.deepEqual(body.subarray(0, header.length), header)
  assert.deepEqual(request.subarray(-32), tag(body))
  body[1] = 1
  const response = Buffer.concat([body, utf('local'), utf('[Test]'), Buffer.from(silence ? [0, 8] : [0])])
  return Buffer.concat([response, tag(response)])
}

async function exercise (bridged) {
  assert.deepEqual(listener(), [], 'test port occupied')
  const cwd = fs.mkdtempSync(path.join(root, 'build/bridge-mute-'))
  const prefix = 'bm' + randomBytes(5).toString('hex')
  const clients = new Set()
  const history = []
  const checks = []
  const key = bridged && randomBytes(32)
  let child, closed, stopping, failure, log = ''
  async function wait (predicate, label, timeout = 15000) {
    const deadline = performance.now() + timeout
    for (;;) {
      if (interrupted || failure) throw interrupted || failure
      if (closed && !stopping) throw Error('unexpected server exit')
      const value = predicate()
      if (value) return value
      if (performance.now() > deadline) throw Error(`timeout: ${label}`)
      await sleep(30)
    }
  }
  async function login (suffix) {
    assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
    const username = prefix + suffix
    const bot = mineflayer.createBot({ host, port, username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny', logErrors: false })
    clients.add(bot)
    history.push(bot)
    bot.lines = []
    bot.challenges = []
    bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
    bot.on('error', error => { if (!bot.closing) failure = error })
    bot.once('end', () => {
      clients.delete(bot)
      if (!bot.closing) failure = Error(`unexpected disconnect: ${username}`)
    })
    bot.sendReply = data => bot._client.write('custom_payload', { channel, data })
    bot._client.on('custom_payload', packet => {
      if (packet.channel !== channel || bot.closing) return
      try {
        assert(bridged, 'unconfigured server requested a bridge identity')
        const normal = reply(key, bot, packet.data, false)
        bot.challenges.push({ at: performance.now(), normal, silent: reply(key, bot, packet.data, true) })
        if (suffix !== 'A') bot.sendReply(normal)
      } catch (error) { failure = error }
    })
    bot.expect = (text, start = 0) => wait(() => bot.lines.slice(start).find(line => line.includes(text)), `${suffix} ${text}`)
    bot.ask = (command, text) => {
      const start = bot.lines.length
      bot.chat(command)
      return bot.expect(text, start)
    }
    await bot.expect('独立测试档案')
    assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
    if (bridged) await wait(() => bot.challenges.length, 'signed request')
    return bot
  }
  async function post (sender, audience, expected = '[大厅]') {
    const token = 'line' + randomBytes(6).toString('hex')
    const line = `${expected} ${bridged ? '[Test] ' : ''}${sender.username} » ${token}`
    await sender.ask(token, audience.length ? line : expected)
    await Promise.all(audience.map(bot => bot.expect(line)))
    // Keep the old connections in the audit. A delayed or replayed message must also fail.
    checks.push(() => {
      for (const bot of history) {
        assert.deepEqual(bot.lines.filter(text => text.includes(token)), audience.includes(bot) ? [line] : [], `${bot.username} ${token}`)
      }
    })
  }
  async function reconnect (previous, witness, raid) {
    const start = witness.lines.length
    previous.closing = true
    previous.quit()
    await wait(() => !clients.has(previous), 'old connection closed')
    if (raid) await wait(() => Object.values(witness.entities).some(entity => entity.name === 'mannequin'), 'detached seat')
    else await witness.expect('[-] [Test] ' + previous.username, start)
    const next = await login('A')
    assert.equal(next._client.uuid, previous._client.uuid)
    if (raid) await next.expect(raid)
    await post(next, [], pending)
    next.sendReply(previous.challenges.at(-1).normal)
    await next.ask('/cv identity', pending)
    await post(next, [], pending)
    return next
  }
  try {
    if (bridged) fs.writeFileSync(path.join(cwd, 'test.key'), key, { mode: 0o600, flag: 'wx' })
    child = spawn(launcher, [], { cwd, env: {
      PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
      JAVA_OPTS: '-Djava.awt.headless=true', CRAFTOV_CONTENT: path.join(root, 'build/world-content'),
      CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '3',
      ...(bridged ? { CRAFTOV_BRIDGE_FILE: 'test.key' } : {})
    } })
    child.once('close', () => { closed = true })
    child.once('error', error => { failure = error })
    child.stdin.on('error', error => { failure = error })
    for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', chunk => { log = (log + chunk).slice(-8000) })
    await wait(() => log.includes(`${host}:${port} maps=`), 'server ready', 45000)
    let a = await login('A')
    const b = await login('B'), c = await login('C'), d = await login('D')
    if (bridged) {
      await post(a, [], pending)
      await post(b, [a, b, c, d])
      a.sendReply(a.challenges.at(-1).silent)
      await a.ask('/cv identity', confirmed)
      await post(a, [], muted)
      a = await reconnect(a, b)
      a.sendReply(a.challenges.at(-1).normal)
      await a.ask('/cv identity', confirmed)
    } else await a.ask('/cv identity', '使用普通玩家权限')
    await post(a, [a, b, c, d])
    await a.ask('/sc unavailable', '该频道不可用或没有权限')
    await a.ask('/party invite ' + b.username, '已发出邀请')
    await b.ask('/party accept', '已加入小队')
    await Promise.all([a, c].map(bot => bot.ask('/cv queue proving NORMAL', '已加入匹配')))
    const seat = async bot => (await bot.expect('· proving · 小队')).match(/行动 #(\d+) · proving · 小队 (\d+)/)[0]
    const team = await seat(a)
    assert.equal(await seat(b), team)
    const other = await seat(c)
    assert.equal(other.split(' · ')[0], team.split(' · ')[0])
    assert.notEqual(other, team)
    await post(a, [a, b], '[小队]')
    await post(c, [c], '[小队]')
    await post(d, [d])
    if (bridged) {
      a = await reconnect(a, b, team)
      await post(b, [a, b], '[小队]')
      const snapshot = a.challenges.at(-1)
      a.sendReply(snapshot.silent)
      await a.ask('/cv identity', confirmed)
      await post(a, [], muted)
      await a.ask('/sc unavailable', '行动中只能使用小队聊天')
      console.log('Checking real refresh and expiry with no response to the next challenge')
      await wait(() => a.challenges.at(-1) !== snapshot, 'periodic refresh', 26000)
      await post(a, [], muted)
      await wait(() => performance.now() - snapshot.at >= 30200, 'snapshot expired', 32000)
      await a.ask('/cv identity', pending)
      await post(a, [], pending)
      await post(b, [a, b], '[小队]')
      a.sendReply(a.challenges.at(-1).normal)
      await a.ask('/cv identity', confirmed)
      await post(a, [a, b], '[小队]')
    }
    await Promise.all([...clients].map(bot => bot.ask('/cv identity', bridged ? confirmed : '使用普通玩家权限')))
    for (const check of checks) check()
    for (const peer of [b, c, d]) {
      assert(!peer.lines.some(line => line.includes('无法发言')), 'a refusal must only reach its sender')
    }
    for (const bot of clients) { bot.closing = true; bot.quit() }
    stopping = true
    child.stdin.write('stop\n')
    await wait(() => closed && clients.size === 0, 'shutdown', 30000)
    assert.equal(child.exitCode, 0)
    assert.deepEqual(listener(), [])
    console.log(`PASS ${bridged ? 'signed identity, mute, lobby and raid reconnect, expiry and recovery' : 'no bridge'}: ${checks.length} messages, four players, same raid, two squads and lobby`)
  } catch (error) {
    console.error(log, history.map(bot => bot.lines.slice(-5)))
    throw error
  } finally {
    for (const bot of clients) { bot.closing = true; bot.quit() }
    if (child && !closed) {
      const done = new Promise(resolve => child.once('close', resolve))
      if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
      await done
    }
    fs.rmSync(cwd, { recursive: true, force: true })
  }
}

exercise(false).then(() => exercise(true)).catch(error => { console.error(error); process.exitCode = 1 })
